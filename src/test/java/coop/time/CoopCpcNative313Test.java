package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.Misc;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.converters.*;
import com.thoughtworks.xstream.io.*;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.session.CoopSessionState;
import java.awt.Color;
import java.lang.reflect.Constructor;
import java.nio.file.Path;
import java.nio.file.Files;
import java.lang.reflect.Field;
import org.codehaus.janino.JavaSourceClassLoader;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.testing.RecordingNetService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopBarReturnMemory297Test.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Memory, BarCMD, FireBest, expression and CPC callbacks with a finite campaign/API shell. */
class CoopCpcNative313Test {
    @TempDir static Path nativeFiles;
    static SettingsAPI beforeSettings;
    static Field scriptLoaderField;
    static Object beforeScriptLoader;
    static final String OPEN = "cpc_startBar";
    static final String PICK = "cpc_pickContactBP";
    static final String WEAPON = "lightmg";
    static final int CASH = 10000;
    static final int PRICE = 1750;
    static final int QUANTITY = 2;

    @BeforeAll static void loadMemory() throws Exception {
        beforeSettings = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        CoopBarReturnMemory297Test.nativeRoot = nativeFiles;
        nativeRuntime();
        Path settings = nativeFiles.resolve("com/fs/starfarer/settings/StarfarerSettings.java");
        Files.writeString(settings, Files.readString(settings).replace(
                "com.fs.starfarer.api.impl.campaign.rulecmd\"",
                "com.fs.starfarer.api.impl.campaign.rulecmd\").put(\"com.fs.starfarer.api.impl.campaign.rulecmd.missions\""));
        Path core = Path.of("offline-deps/starsector-core").toAbsolutePath();
        CoopNativeFixtureCompiler297.compile(nativeFiles, core.resolve("json.jar").toString(), settings);
        scriptLoaderField = Arrays.stream(Class.forName("com.fs.starfarer.loading.scripts.ScriptStore")
                .getDeclaredFields()).filter(f -> f.getType() == JavaSourceClassLoader.class).findFirst().orElseThrow();
        scriptLoaderField.setAccessible(true);
        beforeScriptLoader = scriptLoaderField.get(null);
        scriptLoaderField.set(null, new JavaSourceClassLoader(nativeLoader));
    }

    @AfterAll static void unloadMemory() throws Exception {
        if (scriptLoaderField != null) scriptLoaderField.set(null, beforeScriptLoader);
        closeNativeRuntime();
        Global.setSettings(beforeSettings);
    }

    static final class Contract extends CustomProductionContract {
        transient PersonAPI fixtureGiver;
        transient boolean dealer;

        @Override protected boolean create(MarketAPI at, boolean bar) {
            personOverride = fixtureGiver;
            market = at;
            faction = personOverride.getFaction();
            maxCapacity = 50000;
            costMult = 1.75f;
            armsDealer = dealer;
            weapons.add(WEAPON);
            setStartingStage(Stage.WAITING);
            connectWithDaysElapsed(Stage.WAITING, Stage.DELIVERED, PROD_DAYS);
            return setPersonMissionRef(personOverride, "$cpc_ref");
        }

        int orderPrice() { return cost; }

        CargoAPI manifest() { return data.data.values().iterator().next(); }
    }

    static final class Offer extends HubMissionBarEventWrapper {
        Offer(Contract contract) {
            super("cpc");
            mission = contract;
        }
    }

    static final class FixtureStorage extends StoragePlugin {
        private final CargoAPI fixtureCargo;

        FixtureStorage(CargoAPI cargo) { fixtureCargo = cargo; }

        @Override public CargoAPI getCargo() { return fixtureCargo; }
    }

    static final class RuleTable {
        private final Constructor<?> ruleCtor;
        private final Constructor<?> exprCtor;
        private final Map<String, List<RuleAPI>> candidates = new LinkedHashMap<>();
        private final Set<String> selected = new LinkedHashSet<>();

        RuleTable() throws Exception {
            ruleCtor = Class.forName("com.fs.starfarer.campaign.rules.ooOO", true, nativeLoader)
                    .getConstructor(String.class, String.class, String.class);
            exprCtor = Class.forName("com.fs.starfarer.campaign.rules.oOOO", true, nativeLoader)
                    .getConstructor(String.class);
            add("cpcOptionBar", "cpc_optionBar", OPEN, List.of());
            add("cpcOfferTextBar4", "DialogOptionSelected", PICK, List.of("$option == " + OPEN, "$cpc_armsDealer"),
                    "$missionId = cpc");
            add("cpcOfferTextBar2", "DialogOptionSelected", PICK, List.of("$option == " + OPEN, "$cpc_military"),
                    "$missionId = cpc");
            add("cpcOfferTextBar1", "DialogOptionSelected", "cpc_pickPlayerBP", List.of("$option == " + OPEN, "$cpc_trade"),
                    "$missionId = cpc");
            add("cpcPickContactBP", "DialogOptionSelected", null, List.of("$option == " + PICK),
                    "Call $cpc_ref pickContactBP");
            add("cpcPickPlayerBP", "DialogOptionSelected", null, List.of("$option == cpc_pickPlayerBP"),
                    "Call $cpc_ref pickPlayerBP");
            add("cpcBPPickedBar", "CPCBlueprintsPicked", null, List.of("$cpc_barEvent"),
                    "$option = contact_acceptBar 0", "FireBest DialogOptionSelected", "Call $cpc_ref repSuccess", "Call $cpc_ref addContacts");
            add("cpcBPPicked", "CPCBlueprintsPicked", null, List.of(),
                    "$option = contact_accept 0", "FireBest DialogOptionSelected", "Call $cpc_ref repSuccess", "Call $cpc_ref addContacts");
            add("contactMissionAcceptGenericBar", "DialogOptionSelected", null, List.of("$option == contact_acceptBar"),
                    "BarCMD accept $missionId", "BarCMD returnFromEvent true");
            add("contactMissionAcceptGeneric", "DialogOptionSelected", null, List.of("$option == contact_accept"),
                    "Call $mHub accept $missionId");
        }

        @SuppressWarnings("unchecked")
        void add(String id, String trigger, String option, List<String> when, String... actions) throws Exception {
            RuleAPI rule = (RuleAPI) ruleCtor.newInstance(id, trigger, String.join("\n", when));
            List<ExpressionAPI> conditions = (List<ExpressionAPI>) rule.getClass().getMethod("getConditions").invoke(rule);
            for (String condition : when) conditions.add((ExpressionAPI) exprCtor.newInstance(condition));
            List<ExpressionAPI> script = (List<ExpressionAPI>) rule.getClass().getMethod("getScript").invoke(rule);
            for (String action : actions) script.add((ExpressionAPI) exprCtor.newInstance(action));
            if (option != null) {
                Option row = new Option();
                row.id = option;
                row.text = option;
                rule.getOptions().add(row);
            }
            candidates.computeIfAbsent(trigger, ignored -> new ArrayList<>()).add(rule);
        }

        @SuppressWarnings("unchecked")
        RuleAPI match(String trigger, InteractionDialogAPI dialog, Map<String, MemoryAPI> map) throws Exception {
            for (RuleAPI rule : candidates.getOrDefault(trigger, List.of())) {
                List<ExpressionAPI> conditions = (List<ExpressionAPI>) rule.getClass().getMethod("getConditions").invoke(rule);
                boolean matches = true;
                for (ExpressionAPI expression : conditions) {
                    if (!(boolean) expression.getClass().getMethod("isTrueFor", String.class, InteractionDialogAPI.class, Map.class)
                            .invoke(expression, rule.getId(), dialog, map)) {
                        matches = false;
                        break;
                    }
                }
                if (matches) {
                    selected.add(rule.getId());
                    return rule;
                }
            }
            return null;
        }

        @SuppressWarnings("unchecked")
        RulesAPI apiBoundary() {
            return api(RulesAPI.class, (method, arguments) -> switch (method) {
                case "getBestMatching" -> match((String) arguments[1], (InteractionDialogAPI) arguments[2],
                        (Map<String, MemoryAPI>) arguments[3]);
                case "performTokenReplacement" -> arguments[1];
                default -> null;
            });
        }
    }

    static final class WeaponsOnlyCargo extends com.fs.starfarer.campaign.fleet.CargoData {
        private final Map<String, Integer> selectedWeapons = new LinkedHashMap<>();

        WeaponsOnlyCargo(boolean unlimited) { super(unlimited); }

        @Override public void initMothballedShips(String factionId) {
            // This fixture sheet has no hulls.
        }

        @Override public void addWeapons(String id, int count) {
            // Native CargoItemStack needs the graphical game's global spec registry.
            selectedWeapons.merge(id, count, Integer::sum);
        }

        @Override public List<CargoItemQuantity<String>> getWeapons() {
            return selectedWeapons.entrySet().stream()
                    .map(e -> new CargoItemQuantity<>(e.getKey(), e.getValue())).toList();
        }

        @Override public void addAll(CargoAPI other, boolean mothballed) {
            assertTrue(mothballed);
            for (var item : other.getWeapons()) addWeapons(item.getItem(), item.getCount());
        }
    }

    static CargoAPI cargo() { return new WeaponsOnlyCargo(false); }

    static int quantity(CargoAPI cargo) {
        return cargo.getWeapons().stream().filter(q -> WEAPON.equals(q.getItem())).mapToInt(q -> q.getCount()).sum();
    }

    static final class Game implements AutoCloseable {
        final SettingsAPI oldSettings = Global.getSettings();
        final SectorAPI oldSector = Global.getSector();
        final FactoryAPI oldFactory = Global.getFactory();
        final MemoryAPI entityMemory = memory();
        final MemoryAPI personMemory = memory();
        final MemoryAPI worldMemory = memory();
        final MemoryAPI factionMemory = memory();
        final Map<String, Object> persistent = new LinkedHashMap<>();
        final Map<String, MemoryAPI> map;
        final CoopBattleBridge bridge;
        final RecordingNetService net;
        final Set<Object> options = new LinkedHashSet<>();
        final List<Object> intel = new ArrayList<>();
        final List<Object> scripts = new ArrayList<>();
        final CoopMarketDialogMemory protection = new CoopMarketDialogMemory();
        final RuleTable rules = new RuleTable();
        final CargoAPI inventory = cargo();
        final FixtureStorage storage = new FixtureStorage(cargo());
        final InteractionDialogAPI dialog;
        final SectorAPI sector;
        final NativeBar bar;
        final MarketAPI market;
        final PersonAPI giver;
        final FactionAPI faction;
        final Contract contract;
        final Offer offer;
        PersonAPI activePerson;
        InteractionDialogPlugin current;
        CustomProductionPickerDelegate picker;

        Game(CoopSessionState session, String kind) throws Exception {
            var weapon = api(WeaponSpecAPI.class, (m,a) -> switch (m) {
                case "getWeaponId" -> WEAPON;
                case "getWeaponName", "getName" -> "Light machine gun";
                case "getBaseValue" -> 500f;
                default -> null;
            });
            Global.setSettings(api(SettingsAPI.class, (m,a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getWeaponSpec" -> weapon;
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            var data = api(FleetDataAPI.class, (m,a) -> m.equals("getMembersListCopy") ? List.of() : null);
            var fleet = api(CampaignFleetAPI.class, (m,a) -> switch (m) {
                case "getFleetData" -> data;
                case "getCargo" -> inventory;
                default -> null;
            });
            Global.setFactory(api(FactoryAPI.class, (m,a) -> switch (m) {
                case "createEmptyFleet" -> fleet;
                case "createCargo" -> new WeaponsOnlyCargo((boolean)a[0]);
                default -> null;
            }));
            inventory.getCredits().set(CASH);
            var doctrine = api(FactionDoctrineAPI.class, (m,a) -> null);
            faction = api(FactionAPI.class, (m,a) -> switch (m) {
                case "getId" -> "independent";
                case "getDoctrine" -> doctrine;
                case "getMemory", "getMemoryWithoutUpdate" -> factionMemory;
                case "getBaseUIColor" -> Color.WHITE;
                default -> null;
            });
            var submarket = api(SubmarketAPI.class, (m,a) -> m.equals("getPlugin") ? storage : null);
            var dynamics = api(DynamicStatsAPI.class, (m,a) -> m.equals("getMod") ? new StatBonus() : null);
            var stats = api(MutableMarketStatsAPI.class, (m,a) -> m.equals("getDynamic") ? dynamics : null);
            market = api(MarketAPI.class, (m,a) -> switch (m) {
                case "getId" -> "fixture-market";
                case "getName" -> "Contract market";
                case "getFactionId" -> faction.getId();
                case "getFaction" -> faction;
                case "getSubmarket" -> submarket;
                case "getMemory", "getMemoryWithoutUpdate" -> entityMemory;
                case "getStats" -> stats;
                case "isHidden" -> true;
                default -> null;
            });
            giver = api(PersonAPI.class, (m,a) -> switch (m) {
                case "getId" -> "fixture-giver";
                case "getMemory", "getMemoryWithoutUpdate" -> personMemory;
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getManOrWoman" -> "person";
                case "getNameString" -> "Contract giver";
                case "getName" -> new FullName("Contract", "Giver", FullName.Gender.ANY);
                case "hasTag" -> kind.equals(a[0]);
                default -> null;
            });
            var target = api(SectorEntityToken.class, (m,a) -> switch (m) {
                case "getId" -> market.getId();
                case "getMarket" -> market;
                case "getMemory", "getMemoryWithoutUpdate" -> entityMemory;
                case "getFaction" -> faction;
                case "getActivePerson" -> activePerson;
                case "setActivePerson" -> { activePerson = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m,a) -> switch (m) {
                case "hasOption" -> options.contains(a[0]);
                case "addOption" -> { options.add(a[1]); yield null; }
                case "clearOptions" -> { options.clear(); yield null; }
                default -> null;
            });
            var text = api(TextPanelAPI.class, (m,a) -> null);
            var visual = api(VisualPanelAPI.class, (m,a) -> null);
            dialog = api(InteractionDialogAPI.class, (m,a) -> switch (m) {
                case "getPlugin" -> current;
                case "setPlugin" -> { current = (InteractionDialogPlugin) a[0]; yield null; }
                case "getInteractionTarget" -> target;
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                case "showCustomProductionPicker" -> { picker = (CustomProductionPickerDelegate) a[0]; yield null; }
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m,a) -> switch (m) {
                case "getCurrentInteractionDialog" -> dialog;
                case "isShowingDialog" -> true;
                default -> null;
            });
            var plugins = api(PluginPickerAPI.class, (m,a) -> null);
            var economy = api(EconomyAPI.class, (m,a) -> null);
            var intelManager = api(IntelManagerAPI.class, (m,a) -> {
                if (m.equals("addIntel")) intel.add(a[0]);
                return null;
            });
            var character = api(CharacterDataAPI.class, (m,a) -> m.equals("getMemory") ? worldMemory : null);
            sector = api(SectorAPI.class, (m,a) -> switch (m) {
                case "getRules" -> rules.apiBoundary();
                case "getCharacterData" -> character;
                case "getPlayerFleet" -> fleet;
                case "getPlayerPerson" -> giver;
                case "getFaction" -> faction;
                case "getCampaignUI" -> ui;
                case "getMemory", "getMemoryWithoutUpdate" -> worldMemory;
                case "getPersistentData" -> persistent;
                case "getPluginPicker" -> plugins;
                case "getEconomy" -> economy;
                case "getIntelManager" -> intelManager;
                case "isPaused" -> paused();
                case "setPaused" -> { pause((boolean) a[0]); yield null; }
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add(a[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            var page = new RuleBasedInteractionDialogPluginImpl();
            page.setEmbeddedMode(true);
            page.init(dialog);
            map = page.getMemoryMap();
            net = new RecordingNetService(session.role());
            bridge = new CoopBattleBridge(net, session, () -> 1000L, new CoopSharedPauseCoordinator());
            bar = new NativeBar(dialog, new CoopStationMarketDialog(page, bridge, dialog), map);
            current = bar;
            contract = new Contract();
            contract.setMissionId("cpc");
            contract.setGenRandom(new Random(4L));
            contract.fixtureGiver = giver;
            contract.dealer = kind.equals(Tags.CONTACT_UNDERWORLD);
            offer = new Offer(contract);
            offer.wasShownAtMarket(market);
            new PortsideBarData().getEvents().add(offer);
            new BarEventManager();
            offer.addPromptAndOption(dialog, map);
            assertEquals(Set.of(OPEN), options);
            assertSame(entityMemory, map.get(MemKeys.LOCAL));
            assertSame(contract, personMemory.get("$cpc_ref"));
            assertEquals(0f, personMemory.getExpire("$cpc_barEvent"));
        }

        void worldFrame(boolean protect) throws Exception {
            if (protect) protection.tick(sector);
            pause(false);
            entityMemory.advance(.016f);
            personMemory.advance(.016f);
        }

        void open(String id) {
            current.optionSelected(id, id);
        }

        void pick() {
            assertTrue(options.contains(PICK));
            open(PICK);
            assertNotNull(picker);
            assertEquals(Set.of(WEAPON), picker.getAvailableWeapons());
            assertEquals(1.75f, picker.getCostMult());
            assertEquals(50000f, picker.getMaximumValue());
        }

        void submit() {
            var item = api(FactionProductionAPI.ItemInProductionAPI.class, (m,a) -> switch (m) {
                case "getSpecId" -> WEAPON;
                case "getQuantity" -> QUANTITY;
                case "getType" -> FactionProductionAPI.ProductionItemType.WEAPON;
                default -> null;
            });
            var selection = api(FactionProductionAPI.class, (m,a) -> switch (m) {
                case "getCurrent" -> List.of(item);
                case "getTotalCurrentCost" -> PRICE;
                default -> null;
            });
            picker.notifyProductionSelected(selection);
            picker = null;
        }

        Contract reload() {
            // Stable fixture world references are external to the contract graph; the native order,
            // cargo, stages, connection and recorded credit balance go through the engine's XStream.
            var refById = Map.of("person", giver, "market", market, "faction", faction,
                    "memory", personMemory, "world", worldMemory, "entity", entityMemory);
            XStream codec = new XStream(new DomDriver());
            XStream.setupDefaultSecurity(codec);
            codec.registerConverter(new Converter() {
                @Override public boolean canConvert(Class type) { return type == WeaponsOnlyCargo.class; }
                @Override public void marshal(Object source, HierarchicalStreamWriter out, MarshallingContext context) {
                    for (var slot : ((WeaponsOnlyCargo) source).getWeapons()) {
                        out.startNode("weapon");
                        out.addAttribute("id", slot.getItem());
                        out.setValue(Integer.toString(slot.getCount()));
                        out.endNode();
                    }
                }
                @Override public Object unmarshal(HierarchicalStreamReader in, UnmarshallingContext context) {
                    var cargo = new WeaponsOnlyCargo(true);
                    while (in.hasMoreChildren()) {
                        in.moveDown();
                        assertEquals("weapon", in.getNodeName());
                        cargo.addWeapons(in.getAttribute("id"), Integer.parseInt(in.getValue()));
                        in.moveUp();
                    }
                    return cargo;
                }
            }, XStream.PRIORITY_VERY_HIGH);
            codec.allowTypesByWildcard(new String[]{"coop.time.CoopCpcNative313Test**", "com.fs.starfarer.**",
                    "java.util.**", "jdk.proxy*.*"});
            var proxyAlias = com.thoughtworks.xstream.mapper.DynamicProxyMapper.DynamicProxy.class;
            codec.allowTypes(new Class<?>[]{proxyAlias});
            codec.registerConverter(new SingleValueConverter() {
                @Override public boolean canConvert(Class type) {
                    return type == proxyAlias || java.lang.reflect.Proxy.isProxyClass(type);
                }
                @Override public String toString(Object object) {
                    return refById.entrySet().stream().filter(e -> e.getValue() == object).findFirst().orElseThrow().getKey();
                }
                @Override public Object fromString(String id) { return refById.get(id); }
            }, XStream.PRIORITY_VERY_HIGH);
            for (Object ref : refById.values()) {
                if (java.lang.reflect.Proxy.isProxyClass(ref.getClass())) continue;
                codec.registerConverter(new SingleValueConverter() {
                    @Override public boolean canConvert(Class type) { return type == ref.getClass(); }
                    @Override public String toString(Object object) {
                        return refById.entrySet().stream().filter(e -> e.getValue() == object).findFirst().orElseThrow().getKey();
                    }
                    @Override public Object fromString(String id) { return refById.get(id); }
                }, XStream.PRIORITY_VERY_HIGH);
            }
            var save = new LinkedHashMap<String, Object>();
            save.put("intel", contract);
            save.put("credits", inventory.getCredits());
            String xml = codec.toXML(save);
            var loaded = (Map<?, ?>) codec.fromXML(xml);
            assertEquals(CASH - PRICE, ((com.fs.starfarer.api.util.MutableValue) loaded.get("credits")).get());
            return (Contract) loaded.get("intel");
        }

        void checkAcceptedAndDeliver() {
            assertEquals(CASH - PRICE, inventory.getCredits().get());
            assertEquals(0, quantity(inventory));
            assertEquals(0, quantity(storage.getCargo()));
            assertEquals(List.of(contract), intel);
            assertTrue(scripts.contains(contract));
            assertEquals(CustomProductionContract.Stage.WAITING, contract.getCurrentStage());
            assertEquals(PRICE, contract.orderPrice());
            assertEquals(QUANTITY, quantity(contract.manifest()));
            assertSame(bar, current);
            assertEquals(Set.of("barContinue"), options);
            assertFalse(entityMemory.contains("$BarCMD"));

            Contract loaded = reload();
            assertNotSame(contract, loaded);
            assertEquals(CustomProductionContract.Stage.WAITING, loaded.getCurrentStage());
            assertEquals(PRICE, loaded.orderPrice());
            assertEquals(QUANTITY, quantity(loaded.manifest()));
            loaded.setCurrentStage(CustomProductionContract.Stage.DELIVERED, null, null);
            assertEquals(SubmarketPlugin.OnClickAction.OPEN_SUBMARKET, storage.getOnClickAction(null));
            assertEquals(QUANTITY, quantity(storage.getCargo()));
            assertEquals(CASH - PRICE, inventory.getCredits().get());
            assertEquals(0, quantity(inventory));
        }

        @Override public void close() {
            protection.release();
            bridge.close();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    @TestFactory Collection<DynamicTest> nativeArmsDealerAndMilitaryBuyAcrossRoomSeats() {
        var tests = new ArrayList<DynamicTest>();
        for (int size : List.of(2,3,4)) {
            for (int seat = 0; seat < size; seat++) {
                int who = seat;
                tests.add(DynamicTest.dynamicTest(size + " players " + "HABC".charAt(who), () -> {
                    var room = new Room(size);
                    String kind = (who + size) % 2 == 0 ? Tags.CONTACT_UNDERWORLD : Tags.CONTACT_MILITARY;
                    try (var game = new Game(room.players.get(who), kind)) {
                        game.worldFrame(true);
                        game.open(OPEN);
                        game.worldFrame(true);
                        game.pick();
                        game.worldFrame(true);
                        game.submit();
                        game.checkAcceptedAndDeliver();
                    }
                }));
            }
        }
        return tests;
    }

    @Test void closingPickerWithoutSelectionDoesNotDebit() throws Exception {
        try (var game = new Game(new Room(2).host, Tags.CONTACT_UNDERWORLD)) {
            game.open(OPEN);
            game.pick();
            // The API commits only through notifyProductionSelected; cancel does not call it.
            game.picker = null;
            assertEquals(CASH, game.inventory.getCredits().get());
            assertTrue(game.intel.isEmpty());
            assertEquals(0, quantity(game.storage.getCargo()));
        }
    }

    @Test void oldInitialOfferCanFailWithoutAnExceptionWhenMemoryExpires() throws Exception {
        try (var game = new Game(new Room(2).host, Tags.CONTACT_UNDERWORLD)) {
            game.worldFrame(false);
            assertFalse(game.personMemory.contains("$cpc_armsDealer"));
            assertSame(game.contract, game.personMemory.get("$cpc_ref"));
            game.open(OPEN);
            assertFalse(game.rules.selected.contains("cpcOfferTextBar4"));
            assertFalse(game.options.contains(PICK));
            assertEquals(CASH, game.inventory.getCredits().get());
        }
    }
}
