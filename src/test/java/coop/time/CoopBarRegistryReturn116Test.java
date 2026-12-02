package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.MakeOptionOpenCore;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.util.*;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;

import static coop.time.CoopBarReturnMemory297Test.memory;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Observed stock opening IDs drive real BarCMD, native timers and market return.
 * Per-mission compilation/generation and post-accept business are separate fixtures/audits.
 */
class CoopBarRegistryReturn116Test {
    @TempDir static Path temp;

    @BeforeAll static void openNative() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot = temp;
        CoopBarReturnMemory297Test.nativeRuntime();
    }

    @AfterAll static void closeNative() throws Exception {
        CoopBarReturnMemory297Test.closeNativeRuntime();
    }

    record Profile(String source, String mission, String open) {}

    @TestFactory Collection<DynamicTest> everyConfiguredOpeningReturnsTwice() throws Exception {
        var profiles = new ArrayList<Profile>();
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/bar-profiles-116.tsv"))) {
            for (String line : new String(input.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                String[] row = line.split("\\t");
                profiles.add(new Profile(row[0], row[1], row[2]));
            }
        }
        assertEquals(30, profiles.size());
        assertEquals(29L, profiles.stream().map(p -> p.source + "/" + p.mission).distinct().count());
        var result = new ArrayList<DynamicTest>();
        for (int players : List.of(2, 3, 4)) {
            for (int seat : List.of(0, players - 1)) {
                for (var profile : profiles) {
                    result.add(DynamicTest.dynamicTest(players + "p/" + "HABC".charAt(seat) + "/"
                            + profile.source() + "/" + profile.open(), () -> {
                        var session = new CoopBarReturnMemory297Test.Room(players).players.get(seat);
                        try (var rig = new Rig(session, profile)) {
                            rig.pass(false);
                            rig.pass(true);
                        }
                    }));
                }
            }
        }
        return result;
    }

    private static final class Wrapper extends HubMissionBarEventWrapper {
        final CoopGuestActiveOffer312Test.Mission representative;
        Wrapper(String id, PersonAPI giver) {
            super(id);
            representative = new CoopGuestActiveOffer312Test.Mission(giver);
            representative.setMissionId(id);
            representative.created = 1;
            mission = representative;
        }
        @Override public boolean shouldShowAtMarket(MarketAPI market) {
            mission = representative;
            return true;
        }
    }

    private static final class Rig implements AutoCloseable {
        final SettingsAPI previousSettings = Global.getSettings();
        final FactoryAPI previousFactory = Global.getFactory();
        final SectorAPI previousSector = Global.getSector();
        final MemoryAPI entity = memory();
        final MemoryAPI person = memory();
        final MemoryAPI world = memory();
        final MemoryAPI marketMemory = memory();
        final Map<String, MemoryAPI> map = new HashMap<>();
        final Set<Object> options = new LinkedHashSet<>();
        final CoopMarketDialogMemory protector = new CoopMarketDialogMemory();
        final List<CampaignUIAPI.CoreUITradeMode> restored = new ArrayList<>();
        final Profile profile;
        final SectorAPI sector;
        final PersonAPI giver;
        final InteractionDialogAPI dialog;
        final RuleBasedInteractionDialogPluginImpl page;
        final CoopStationMarketDialog station;
        final CoopBattleBridge bridge;
        PersonAPI activePerson;
        InteractionDialogPlugin current;
        Wrapper task;

        Rig(CoopSessionState session, Profile profile) throws Exception {
            this.profile = profile;
            Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo")
                    ? api(CargoAPI.class, (n, b) -> null) : null));
            Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getColor" -> java.awt.Color.WHITE;
                case "getInt" -> 1;
                case "getFloat" -> 1f;
                default -> null;
            }));
            var faction = api(FactionAPI.class, (m, a) -> m.equals("getMemory") ? world : null);
            var market = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "bar-market";
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                default -> null;
            });
            var rel = api(RelationshipAPI.class, (m, a) -> null);
            giver = api(PersonAPI.class, (m, a) -> switch (m) {
                case "getFaction" -> faction;
                case "getRelToPlayer" -> rel;
                case "getImportance" -> PersonImportance.MEDIUM;
                case "getMemory", "getMemoryWithoutUpdate" -> person;
                default -> null;
            });
            var target = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId", "getName" -> "bar-market";
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> entity;
                case "getActivePerson" -> activePerson;
                case "setActivePerson" -> { activePerson = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "hasOption" -> options.contains(a[0]);
                case "clearOptions" -> { options.clear(); yield null; }
                case "addOption" -> { options.add(a[1]); yield null; }
                default -> null;
            });
            dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> current;
                case "setPlugin" -> { current = (InteractionDialogPlugin) a[0]; yield null; }
                case "getInteractionTarget" -> target;
                case "getMemoryMap" -> map;
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> api(TextPanelAPI.class, (n, b) -> null);
                case "getVisualPanel" -> api(VisualPanelAPI.class, (n, b) -> null);
                case "makeOptionOpenCore" -> { restored.add((CampaignUIAPI.CoreUITradeMode) a[2]); yield null; }
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> dialog;
                case "isShowingDialog" -> true;
                default -> null;
            });
            var rules = api(RulesAPI.class, (m, a) -> switch (m) {
                case "getBestMatching" -> dispatch((String) a[1]);
                case "getAllMatching" -> List.of();
                case "performTokenReplacement" -> a[1];
                default -> null;
            });
            var intel = api(IntelManagerAPI.class, (m, a) -> m.equals("getIntel") ? List.of() : null);
            var important = api(ImportantPeopleAPI.class, (m, a) -> null);
            var persistent = new HashMap<String, Object>();
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getCampaignUI" -> ui;
                case "getMemory", "getMemoryWithoutUpdate" -> world;
                case "getRules" -> rules;
                case "getImportantPeople" -> important;
                case "getIntelManager" -> intel;
                case "getTransientScripts" -> List.of();
                case "getPersistentData" -> persistent;
                default -> null;
            });
            Global.setSector(sector);
            new PortsideBarData();
            new BarEventManager();
            map.put(MemKeys.LOCAL, entity);
            map.put(MemKeys.MARKET, marketMemory);
            page = new RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return map; }
                @Override public void updateMemory() {
                    map.put(MemKeys.LOCAL, activePerson == null ? entity : person);
                    if (activePerson == null) map.remove(MemKeys.ENTITY);
                    else map.put(MemKeys.ENTITY, entity);
                }
            };
            page.setEmbeddedMode(true);
            page.init(dialog);
            var net = new RecordingNetService(session.role());
            bridge = new CoopBattleBridge(net, session, () -> 1000L, new CoopSharedPauseCoordinator());
            station = new CoopStationMarketDialog(page, bridge, dialog);
            current = station;
            entity.set("$tradeMode", "SNEAK", 0f);
            entity.set("$menuState", "main", 0f);
        }

        private RuleAPI dispatch(String trigger) {
            if (trigger.startsWith(profile.mission() + "_optionBar"))
                return rule("listed", () -> options.add(profile.open()));
            if ("ReturnFromBar".equals(trigger)) return rule("marketReturnFromBar", () -> {
                options.clear();
                entity.set("$menuState", "main", 0f);
                assertTrue(new MakeOptionOpenCore().execute("marketOptTradeMulti", dialog,
                        Misc.tokenize("marketOpenCoreUI CARGO $tradeMode"), map));
                options.add("marketOpenCoreUI");
            });
            if (!"DialogOptionSelected".equals(trigger)) return null;
            if (profile.open().equals(person.getString("$option"))) return rule("observedOpening", () -> {
                assertSame(giver, activePerson);
                options.clear();
                person.set("$missionId", profile.mission());
                options.add("contact_acceptBar");
                options.add("contact_declineBarNoContinue");
            });
            return null;
        }

        private static RuleAPI rule(String id, Runnable script) {
            return api(RuleAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "getOptions", "getScriptCopy" -> List.of();
                case "runScript" -> { script.run(); yield null; }
                default -> null;
            });
        }

        void pass(boolean accept) throws Exception {
            task = new Wrapper(profile.mission(), giver);
            PortsideBarData.getInstance().getEvents().add(task);
            var bar = new CoopBarReturnMemory297Test.NativeBar(dialog, station, map);
            bar.showOptions(false);
            assertTrue(options.contains(profile.open()));
            advance();
            bar.optionSelected(null, profile.open());
            assertSame(station, current);
            assertSame(person, map.get(MemKeys.LOCAL));
            assertTrue(options.contains("contact_acceptBar"));
            advance();
            if (accept) assertTrue(new BarCMD().execute("contact_acceptBar", dialog,
                    Misc.tokenize("accept $missionId"), map));
            assertTrue(new BarCMD().execute(accept ? "contact_acceptBar" : "contact_declineBarNoContinue",
                    dialog, Misc.tokenize("returnFromEvent " + accept), map));
            assertEquals(accept ? 1 : 0, task.representative.accepted);
            assertSame(entity, map.get(MemKeys.LOCAL));
            assertNull(activePerson);
            assertFalse(entity.contains("$BarCMD"));
            if (accept) {
                assertEquals(Set.of("barContinue"), options);
                advance();
                bar.optionSelected(null, "barContinue");
            }
            assertTrue(options.contains("barLeave"));
            advance();
            current.optionSelected(null, "barLeave");
            assertSame(station, current);
            assertEquals(Set.of("marketOpenCoreUI"), options);
            assertEquals(accept ? 2 : 1, restored.size());
            assertEquals(CampaignUIAPI.CoreUITradeMode.SNEAK, restored.get(restored.size()-1));
            PortsideBarData.getInstance().getEvents().clear();
        }

        private void advance() throws Exception {
            protector.tick(sector);
            CoopBarReturnMemory297Test.pause(false);
            entity.advance(.016f);
            person.advance(.016f);
        }

        @Override public void close() {
            protector.release();
            bridge.close();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }
}
