package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent;
import com.fs.starfarer.api.impl.campaign.missions.HijackingMission;
import com.fs.starfarer.api.loading.BarEventSpec;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopBarSync;
import coop.campaign.CoopMissionBoardSync;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.net.MissionTcpRoom312;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopBarReturnMemory297Test.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Actual loopback guest ingress with native Starsector bar selection, assets and return. */
class CoopHijackBarFlow117Test {
    private static final String HIJACK = "hijack";
    private static final String START = "hijack_startBar";
    private static final String MARKET = "fixture-market";
    private static final long SEED = 5343677L;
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

    @TestFactory Collection<DynamicTest> nativeHijackBarRouteAcrossEverySeat() {
        var cases = new ArrayList<DynamicTest>();
        for (int seats : List.of(2, 3, 4)) {
            for (int seat = 0; seat < seats; seat++) {
                int selected = seat;
                cases.add(DynamicTest.dynamicTest(seats + " seats " + "HABC".charAt(seat),
                        () -> run(seats, selected)));
            }
        }
        return cases;
    }

    private static void run(int seats, int seat) throws Exception {
        try (var room = new MissionTcpRoom312(seats); var world = new World(room.ends.get(seat))) {
            var actor = room.ends.get(seat);
            var loopback = new CampaignLoopback(room, world);
            for (var end : room.ends) end.board().applySnapshot(List.of(offer(SEED, MARKET)));
            world.use();
            actor.replicator().tickBarAcceptance();
            world.enter();
            var shown = world.wrapper();
            var mission = shown.getMission();
            var bar = assertInstanceOf(BarCMD.class, world.current);
            assertSame(shown, bar.getWrapperFor(START));

            // The bug applies to the first host refresh, with the stock native button already printed.
            // Cover both an unpinned host offer and a host pin to the market currently shown.
            if (actor != room.host) loopback.publishFirst(offer(SEED, seat % 2 == 0 ? MARKET : ""));

            world.click(START);
            assertTrue(world.options.contains("hijack_startBar2"));
            world.tick();
            world.click("hijack_startBar2");
            world.tick();
            world.click("hijack_lookBar");
            world.tick();
            world.click("hijack_op1");
            world.tick();
            assertTrue(world.rewards.isEmpty());

            world.click("hijack_op2");
            world.tick();
            world.click("hijack_op3");
            var routing = Set.copyOf(world.options);
            if (routing.contains("contact_acceptNoText")) {
                world.click("contact_acceptNoText");
                assertSame(world.station, world.current, "incorrect contact Continue cannot return to the bar");
                assertTrue(world.options.contains("contact_acceptNoText"), "the same dead Continue remains visible");
            }
            assertAll("native stage 2 must transfer assets and stage 3 must keep the bar route",
                    () -> assertEquals(Set.of("contact_acceptBarNoText"), routing),
                    () -> assertEquals(75000f, world.credits.get()),
                    () -> assertEquals(List.of(world.member), world.rewards, "only the actual offered hull may be granted"),
                    () -> assertSame(world.giver, world.person),
                    () -> assertSame(shown, bar.getWrapperFor(START)),
                    () -> assertSame(mission, shown.getMission()));

            world.tick();
            world.click("contact_acceptBarNoText");
            assertSame(bar, world.current);
            assertNull(world.person);
            assertFalse(world.entity.contains("$BarCMD"));
            assertNull(world.wrapper());
            assertEquals(75000f, world.credits.get());
            assertEquals(List.of(world.member), world.rewards);
            actor.replicator().tickBarAcceptance();
            loopback.await(() -> actor.id().equals(actor.board().claimHolder(HIJACK))
                            && actor.id().equals(room.host.board().claimHolder(HIJACK)),
                    "the native accept is recorded exactly once at the host and actor");
            assertEquals(1L, room.claimsBy(actor.id()));
            for (var end : room.ends) {
                if (end != actor) assertEquals(0L, room.claimsBy(end.id()));
            }
            loopback.publishClaims();
            world.leaveAndReenter();
            assertFalse(world.options.contains(START));
            world.click("barLeave");
            assertSame(world.station, world.current);
        }
    }

    @TestFactory Collection<DynamicTest> detachedHijackChoiceRecoversAcrossGuests() {
        var cases = new ArrayList<DynamicTest>();
        var scenarios = List.of(Stale.CHANGED, Stale.CLAIMED, Stale.ABSENT, Stale.ACTIVE_CHANGED,
                Stale.PINNED_ELSEWHERE, Stale.SEED_UNKNOWN);
        int scenario = 0;
        for (int seats : List.of(2, 3, 4)) {
            for (int seat = 1; seat < seats; seat++) {
                int selected = seat;
                var stale = scenarios.get(scenario++);
                cases.add(DynamicTest.dynamicTest(seats + " seats " + "HABC".charAt(seat) + " " + stale,
                        () -> returnFromDetached(seats, selected, stale)));
            }
        }
        return cases;
    }

    private enum Stale { CHANGED, CLAIMED, ABSENT, ACTIVE_CHANGED, PINNED_ELSEWHERE, SEED_UNKNOWN }

    private static void returnFromDetached(int seats, int seat, Stale stale) throws Exception {
        try (var room = new MissionTcpRoom312(seats); var world = new World(room.ends.get(seat))) {
            var actor = room.ends.get(seat);
            var loopback = new CampaignLoopback(room, world);
            world.enter();
            var original = world.wrapper();
            if (stale == Stale.ACTIVE_CHANGED) {
                loopback.publishFirst(offer(SEED, MARKET));
                world.click(START);
                world.tick();
                world.click("hijack_startBar2");
                assertSame(world.giver, world.person);
            }
            var replacement = switch (stale) {
                case CHANGED, ACTIVE_CHANGED -> List.of(offer(SEED + 1, MARKET));
                case CLAIMED -> List.of(offer(SEED, MARKET).withAcceptedBy(room.host.id()));
                case ABSENT -> List.<CoopMissionBoardSync.Entry>of();
                case PINNED_ELSEWHERE -> List.of(offer(SEED, "other-market"));
                case SEED_UNKNOWN -> List.of(offer(0L, MARKET));
            };
            loopback.replacePool(replacement);
            assertInstanceOf(BarCMD.class, world.current);
            assertFalse(world.options.contains(START), "withdrawing an offer must remove its stale native button");
            assertFalse(world.options.contains("hijack_startBar2"));
            assertNull(world.person);
            assertFalse(world.entity.contains("$BarCMD"));
            assertNotSame(original, world.wrapper());
            assertFalse(world.personMemory.contains("$hijack_ref"), "the abandoned offer must release its giver");
            assertEquals(100000f, world.credits.get());
            assertTrue(world.rewards.isEmpty());

            if (stale == Stale.ACTIVE_CHANGED) world.click("barContinue");
            world.leaveAndReenter();
            if (stale == Stale.CHANGED || stale == Stale.ACTIVE_CHANGED || stale == Stale.SEED_UNKNOWN) {
                assertTrue(world.options.contains(START), "reentering may list the newly generated host offer");
                world.click(START);
                assertSame(world.giver, world.person);
                world.click("contact_declineBarNoContinue");
            } else {
                assertFalse(world.options.contains(START));
            }
            world.click("barLeave");
            assertSame(world.station, world.current);
            loopback.step();
            assertEquals(0L, room.claimsBy(actor.id()));
            assertEquals(100000f, world.credits.get());
            assertTrue(world.rewards.isEmpty());
        }
    }

    private static CoopMissionBoardSync.Entry offer(long seed, String market) {
        return CoopMissionBoardSync.Entry.barOffer(HIJACK, "HubMissionBarEventWrapper", seed, market, 30);
    }

    /** Swaps each campaign API boundary while production TCP attachment, dispatch and reply execute. */
    private static final class CampaignLoopback {
        private final MissionTcpRoom312 room;
        private final World actor;
        private final Map<MissionTcpRoom312.End,SectorAPI> sectors = new LinkedHashMap<>();
        private final Method drain = CoopNetPump.class.getDeclaredMethod("drainInbound");
        CampaignLoopback(MissionTcpRoom312 room, World actor) throws Exception {
            this.room = room;
            this.actor = actor;
            drain.setAccessible(true);
            for (var end : room.ends) {
                if (end == actor.end) {
                    sectors.put(end, actor.sector);
                    continue;
                }
                var memory = memory();
                var sector = api(SectorAPI.class, (m, a) -> switch (m) {
                    case "getMemoryWithoutUpdate" -> memory;
                    case "getEconomy" -> actor.economy;
                    default -> null;
                });
                sectors.put(end, sector);
                Global.setSector(sector);
                new PortsideBarData();
                new BarEventManager();
            }
        }
        void step() throws Exception {
            room.io();
            for (var entry : sectors.entrySet()) {
                Global.setSector(entry.getValue());
                drain.invoke(entry.getKey().pump);
            }
            room.io();
            actor.use();
        }
        void await(BooleanSupplier condition, String failure) throws Exception {
            for (int attempt = 0; attempt < 150; attempt++) {
                step();
                if (condition.getAsBoolean()) return;
                Thread.sleep(2);
            }
            assertTrue(condition.getAsBoolean(), failure);
        }
        void publishFirst(CoopMissionBoardSync.Entry entry) throws Exception {
            replacePool(List.of(entry));
        }
        void replacePool(List<CoopMissionBoardSync.Entry> entries) throws Exception {
            room.clearReceived();
            room.host.board().applySnapshot(entries);
            publishPool();
            await(() -> room.ends.subList(1, room.ends.size()).stream().allMatch(
                    e -> e.net.received.stream().anyMatch(m -> m.type() == CoopMessages.Type.MISSION_POOL_SNAPSHOT)),
                    "every guest receives the host snapshot through the real pump");
        }
        void publishClaims() throws Exception {
            publishPool();
            await(() -> room.ends.stream().allMatch(e ->
                            actor.end.id().equals(e.board().entry(HIJACK).acceptedByPlayerId())),
                    "all seats receive the same final claim owner");
        }
        private void publishPool() {
            var host = room.host;
            host.net.send(CoopMessages.missionPoolSnapshot(host.session.sessionId(), host.net.nextSeq(),
                    room.now.get(), "", CoopMissionBoardSync.encodePool(host.board().pool()), 0));
        }
    }

    /** Only seeded hull/person generation sits at the fixture boundary. */
    private static final class Hijack extends HijackingMission {
        private final World world;
        Hijack(World world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.giver;
            member = world.member;
            price = 25000;
            marines = 100;
            return setPersonMissionRef(personOverride, "$hijack_ref");
        }
    }

    private static final class World implements AutoCloseable {
        final MemoryAPI entity = memory(), global = memory(), factionMemory = memory(), marketMemory = memory();
        final MemoryAPI personMemory = memory();
        final MissionTcpRoom312.End end;
        final PersonAPI giver;
        final EconomyAPI economy;
        final FleetMemberAPI member;
        final MutableValue credits = new MutableValue(100000f);
        final List<FleetMemberAPI> rewards = new ArrayList<>();
        final Set<Object> options = new LinkedHashSet<>();
        final Map<String, Object> saved = new LinkedHashMap<>();
        final List<EveryFrameScript> transients = new ArrayList<>();
        final CoopMarketDialogMemory protection = new CoopMarketDialogMemory();
        final CoopCpcNative313Test.RuleTable rows = new CoopCpcNative313Test.RuleTable();
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final CoopStationMarketDialog station;
        final CoopBattleBridge bridge;
        InteractionDialogPlugin current;
        PersonAPI person;

        World(MissionTcpRoom312.End end) throws Exception {
            this.end = end;
            addHijackRules();
            rows.add("bar_optionSel", "DialogOptionSelected", null, List.of("$option == marketVisitBar"), "BarCMD showOptions");
            rows.add("contactMissionDeclineGenericBarNC", "DialogOptionSelected", null,
                    List.of("$option == contact_declineBarNoContinue"), "BarCMD returnFromEvent false");
            rows.add("marketReturnFromBar", "ReturnFromBar", null, List.of(), "$menuState = main 0", "FireAll PopulateOptions");
            rows.add("marketVisitBarOption", "PopulateOptions", "marketVisitBar", List.of());
            Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getBarEventSpec" -> new BarEventSpec(new JSONObject()
                        .put("bar event id", a[0]).put("plugin", "fixture-native-hijack"));
                case "getInstanceOfScript" -> new Hijack(this);
                case "getInt" -> 3;
                case "getFloat" -> 1f;
                case "getColor" -> java.awt.Color.WHITE;
                case "getString" -> a[a.length - 1];
                default -> null;
            }));
            Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo")
                    ? api(CargoAPI.class, (n, b) -> n.equals("getStacksCopy") ? List.of() : null) : null));
            var faction = api(FactionAPI.class, (m, a) -> switch (m) {
                case "getId" -> "neutral";
                case "isNeutralFaction" -> true;
                case "getMemory", "getMemoryWithoutUpdate" -> factionMemory;
                default -> null;
            });
            var market = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId", "getName" -> MARKET;
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                case "getFaction" -> faction;
                default -> null;
            });
            var otherMarket = api(MarketAPI.class, (m, a) -> m.equals("getId") ? "other-market" : null);
            economy = api(EconomyAPI.class, (m, a) -> m.equals("getMarket")
                    ? MARKET.equals(a[0]) ? market : otherMarket : null);
            giver = api(PersonAPI.class, (m, a) -> switch (m) {
                case "getId", "getNameString" -> "ship-hijacker";
                case "getName" -> new FullName("Ship", "Hijacker", FullName.Gender.ANY);
                case "getManOrWoman", "getPostId" -> "person";
                case "getHisOrHer" -> "their";
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> personMemory;
                default -> null;
            });
            var target = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId", "getName" -> MARKET;
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getMemory", "getMemoryWithoutUpdate" -> entity;
                case "getActivePerson" -> person;
                case "setActivePerson" -> { person = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "addOption" -> { options.add(a[1]); yield null; }
                case "clearOptions" -> { options.clear(); yield null; }
                case "hasOption" -> options.contains(a[0]);
                case "hasOptions" -> !options.isEmpty();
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
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> dialog;
                case "isShowingDialog" -> true;
                default -> null;
            });
            var character = api(CharacterDataAPI.class, (m, a) -> m.equals("getMemory") ? global : null);
            var important = api(ImportantPeopleAPI.class, (m, a) -> null);
            var variant = api(ShipVariantAPI.class, (m, a) -> m.startsWith("getFullDesignation") ? "Fixture ship" : null);
            var hull = api(ShipHullSpecAPI.class, (m, a) -> switch (m) {
                case "getDesignation" -> "Warship";
                case "getHullNameWithDashClass" -> "Fixture-class";
                default -> null;
            });
            member = api(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId" -> "hijacked";
                case "getVariant" -> variant;
                case "getHullSpec" -> hull;
                default -> null;
            });
            var fleetData = api(FleetDataAPI.class, (m, a) -> {
                if (m.equals("addFleetMember")) rewards.add((FleetMemberAPI) a[0]);
                return null;
            });
            var playerCargo = api(CargoAPI.class, (m, a) -> switch (m) {
                case "getCredits" -> credits;
                case "getStacksCopy" -> List.of();
                case "getMarines" -> 100;
                default -> null;
            });
            var player = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getFleetData" -> fleetData;
                case "getCargo" -> playerCargo;
                default -> null;
            });
            var intel = api(IntelManagerAPI.class, (m, a) -> m.equals("getIntel") ? List.of() : null);
            var rules = api(RulesAPI.class, (m, a) -> switch (m) {
                case "getAllMatching" -> {
                    var match = rows.match((String) a[1], (InteractionDialogAPI) a[2], memoryMap(a[3]));
                    yield match == null ? List.of() : List.of(match);
                }
                case "getBestMatching" -> rows.apiBoundary().getBestMatching((String) a[0], (String) a[1],
                        (InteractionDialogAPI) a[2], memoryMap(a[3]));
                case "performTokenReplacement" -> a[1];
                default -> null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getCampaignUI" -> ui;
                case "getEconomy" -> economy;
                case "getIntelManager" -> intel;
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getCharacterData" -> character;
                case "getImportantPeople" -> important;
                case "getPlayerFleet" -> player;
                case "getRules" -> rules;
                case "getPersistentData" -> saved;
                case "hasTransientScript" -> transients.stream().anyMatch(((Class<?>) a[0])::isInstance);
                case "getTransientScripts" -> transients;
                case "addTransientScript" -> { transients.add((EveryFrameScript) a[0]); yield null; }
                default -> null;
            });
            use();
            new PortsideBarData();
            var manager = new BarEventManager();
            var first = new HubMissionBarEventWrapper(HIJACK);
            assertTrue(CoopBarSync.writeEventSeed(first, SEED));
            PortsideBarData.getInstance().addEvent(first);
            // Host start state comes from the native generator; guest pre-sync state represents
            // the same deterministic seed in a loaded/local pool, with no sync yet recorded.
            if (end.net.role() == coop.net.CoopConnectionRole.HOST || end.id().endsWith("-2"))
                registerCreator(manager, first);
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
        private void addHijackRules() throws Exception {
            rows.add("hijackOfferOptionBar", "hijack_optionBar", START, List.of());
            rows.add("hijackOfferTextBar", "DialogOptionSelected", "hijack_startBar2", List.of("$option == " + START),
                    "$missionId = hijack", "AddOption 1 contact_declineBarNoContinue Decline");
            rows.add("hijackOfferTextBar2", "DialogOptionSelected", "hijack_lookBar", List.of("$option == hijack_startBar2"),
                    "Highlight $hijack_price $hijack_marines", "AddOption 1 contact_declineBarNoContinue Decline");
            rows.add("hijackBarLookAtFreighter", "DialogOptionSelected", "hijack_op1", List.of("$option == hijack_lookBar"),
                    "Call $hijack_ref showShip", "DoCanAffordCheck $hijack_price hijack_op1 false",
                    "FireBest HijackNotEnoughMarines", "AddOption 1 contact_declineBarNoContinue Decline");
            rows.add("HijackNotEnoughMarines", "HijackNotEnoughMarines", null, List.of("$player.marines < $hijack_marines"),
                    "SetEnabled hijack_op1 false");
            rows.add("hijackOperation1", "DialogOptionSelected", "hijack_op2", List.of("$option == hijack_op1"));
            rows.add("hijackOperation2", "DialogOptionSelected", "hijack_op3", List.of("$option == hijack_op2"),
                    "RemoveCommodity credits $hijack_price", "AddShip $hijack_member", "Call $hijack_ref repSuccess",
                    "Call $hijack_ref addContacts");
            rows.add("hijackOperation3Bar", "DialogOptionSelected", "contact_acceptBarNoText",
                    List.of("$option == hijack_op3", "$hijack_barEvent"));
            rows.add("hijackOperation3NotBar", "DialogOptionSelected", "contact_acceptNoText",
                    List.of("$option == hijack_op3", "!$hijack_barEvent"));
            rows.add("contactMissionAcceptGenericBarNT", "DialogOptionSelected", null,
                    List.of("$option == contact_acceptBarNoText"), "BarCMD accept $missionId",
                    "FireBest ContactPostAccept", "BarCMD returnFromEvent false");
            rows.add("contactMissionAcceptGenericNT", "DialogOptionSelected", null,
                    List.of("$option == contact_acceptNoText"), "Call $mHub accept $missionId",
                    "FireBest ContactPostAccept", "Call $mHub returnToList");
        }
        @SuppressWarnings("unchecked")
        private static void registerCreator(BarEventManager manager, HubMissionBarEventWrapper event) throws Exception {
            var field = BarEventManager.class.getDeclaredField("barEventCreators");
            field.setAccessible(true);
            var creators = (Map<PortsideBarEvent, BarEventManager.GenericBarEventCreator>) field.get(manager);
            var creator = api(BarEventManager.GenericBarEventCreator.class, (m, a) -> switch (m) {
                case "createBarEvent" -> event;
                case "getBarEventId" -> HIJACK;
                case "getBarEventAcceptedTimeoutDuration" -> 30f;
                default -> null;
            });
            creators.put(event, creator);
            manager.getActive().add(event, 30f);
        }
        HubMissionBarEventWrapper wrapper() {
            use();
            return (HubMissionBarEventWrapper) PortsideBarData.getInstance().getEvents().stream()
                    .filter(event -> HIJACK.equals(event.getBarEventId())).findFirst().orElse(null);
        }
        void use() { Global.setSector(sector); }
        void tick() throws Exception {
            use();
            protection.tick(sector);
            end.replicator().tickBarAcceptance();
            pause(false);
            entity.advance(.016f);
            personMemory.advance(.016f);
        }
        void enter() throws Exception {
            use();
            click("marketVisitBar");
            assertInstanceOf(BarCMD.class, current);
            assertTrue(options.contains("barLeave"));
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
        @Override public void close() {
            use();
            protection.release();
            bridge.close();
        }
    }
}
