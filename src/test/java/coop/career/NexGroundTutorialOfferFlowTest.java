package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopNexMarketInvasion;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import exerelin.ExerelinConstants;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.ColonyManager;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.SectorManager;
import exerelin.campaign.intel.missions.GroundBattleTutorial;
import exerelin.campaign.intel.groundbattle.GBDataManager;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.groundbattle.GroundUnit;
import exerelin.campaign.intel.groundbattle.GroundUnitDef;
import exerelin.campaign.intel.groundbattle.plugins.GeneralPlugin;
import exerelin.campaign.intel.groundbattle.plugins.GroundUnitPlugin;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGroundTutorialOfferFlowTest {
    private final SectorAPI previousSector = Global.getSector();
    private final FactoryAPI previousFactory = Global.getFactory();
    private final SettingsAPI previousSettings = Global.getSettings();

    @AfterEach void restoreEngine() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
        Global.setSettings(previousSettings);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void onlyTheOriginalBarAcceptorCanLeadAndSettleTheNativeIlmDefence(boolean victory) throws Exception {
        try (var world = new World(!victory)) {
            var ledger = new CareerTransfers(world.save, "H");
            var tasks = world.tasks(ledger);
            var guide = new NexGroundTutorialOffer(world.sector, world::docked);
            var frame = new HashMap<String, Object>(Map.of("dockMarket", "inn"));
            NexGroundTutorialOffer.advertise(world.bar, frame);
            for (String seat : List.of("A", "B", "C")) {
                guide.observe(seat, frame);
                tasks.contact(seat, frame);
            }
            assertFalse(world.globals.contains("$nex_gbTut_ref"));
            assertTrue(world.intel.stream().noneMatch(GroundBattleTutorial.class::isInstance));
            var quoteA = guide.card("A");
            var quoteB = guide.card("B");
            assertNotNull(quoteA);
            assertEquals("inn", quoteA.target());
            assertNotNull(quoteB);
            assertNull(guide.card("C"));
            assertTrue(tasks.execute("C", quoteA, "acceptTutorial").contains("变化"));
            var inn = new GuestTutorialDialog(world, "A", world.inn);
            inn.rows(List.of(quoteA));
            assertTrue(inn.choose("coopNexGroundTutorialAccept", "tutorial", quoteA,
                    choice -> tasks.execute("A", quoteA, choice)).contains("已由本人接取"));
            var mission = assertInstanceOf(GroundBattleTutorial.class, world.globals.get("$nex_gbTut_ref"));
            assertEquals(GroundBattleTutorial.Stage.START, mission.getCurrentStage());
            assertEquals("nex_gbTut", mission.getMissionId());
            assertTrue(world.globals.getBoolean("$nex_interactedWithGBTutBarEvent"));
            assertEquals(1, world.intel.stream().filter(GroundBattleTutorial.class::isInstance).count());
            assertTrue(tasks.execute("B", quoteB, "acceptTutorial").contains("变化"));
            assertSame(mission, world.globals.get("$nex_gbTut_ref"));
            String id = NativeCareerMissions.savedIdentity(world.sector, mission);
            assertEquals("A", CareerBoard.table(world.save, "owners").get(id));
            var terms = CoopJson.parseObject(CareerBoard.table(world.save, "nexPrivateContractTerms").get(id));
            assertTrue(((Number) terms.get("credits")).intValue() > 0);
            assertEquals(0, mission.getCreditsReward());
            assertTrue(ledger.pending("H").isEmpty());

            tasks.release();
            var resumed = world.tasks(new CareerTransfers(world.save, "H"));
            assertTrue(resumed.managed(mission));
            var contact = world.people.get(GroundBattleTutorial.PERSON_CONTACT);
            assertNotNull(contact);
            assertSame(world.ilm.market, contact.getMarket());
            assertTrue(contact.getMemoryWithoutUpdate().getBoolean("$nex_gbTut_contact"));
            world.place("A", world.ilm.location);
            world.place("C", world.ilm.location);
            assertTrue(NexMissionSite.atSite(mission, "A", CoopGuestMirrorHandle.current("A"), world.sector, world::docked));
            assertFalse(NexMissionSite.atSite(mission, "C", CoopGuestMirrorHandle.current("C"), world.sector, world::docked));

            resumed.contact("A", Map.of("dockMarket", "ilm", NexMissionWork.TUTORIAL_MARINES, 120));
            var start = tutorialAction(resumed, "A", "start");
            assertTrue(resumed.execute("C", start, "start").contains("变化"));
            try (var ground = new GroundDefinitions()) {
                var firstIlm = new GuestTutorialDialog(world, "A", world.ilm);
                firstIlm.rows(resumed.cards("A"));
                assertTrue(firstIlm.execute("coopNexGroundTutorialMenu", "tutorialMenu"));
                assertTrue(firstIlm.options.contains("coopNexTutorial.start"));
                assertEquals("已提交本人的原生防守部署", firstIlm.choose("coopNexGroundTutorialStart", "start", start,
                        choice -> resumed.execute("A", start, choice)));
                var battle = GroundBattleIntel.getOngoing(world.ilm.market);
                assertNotNull(battle);
                assertEquals(GroundBattleTutorial.Stage.BATTLE, mission.getCurrentStage());
                assertEquals("A", battle.getCustomData().get(NexMissionSite.TUTOR_OWNER));
                assertEquals(1, ledger.pending("A").stream().filter(effect -> Commodities.MARINES.equals(effect.item())).count());
                assertTrue(ledger.pending("B").isEmpty());
                assertTrue(ledger.pending("C").isEmpty());

                world.claim("A", ledger, "COMMODITY");
                assertEquals(160, CoopGuestMirrorHandle.current("A").getCargo().getMarines());
                var deployments = new NexGroundDeployment(world.sector, "H", ledger, () -> true);
                var campaigns = new NativeCareerMissions(world.sector, "H", owner -> true, () -> 100L, () -> 1000L,
                        ledger, new CareerEntitlements(world.save, ledger, null), world::docked);
                campaigns.scan();
                var registered = campaigns.activeIntel();
                assertTrue(registered.containsValue(battle));
                var formation = deployments.cards("A", registered).stream().filter(row -> row.choices().stream()
                        .anyMatch(choice -> "MUSTER.50".equals(choice.id()))).findFirst().orElseThrow();
                assertEquals("此人无法操作", deployments.execute("C", formation, "MUSTER.50", registered));
                assertEquals("等待本人陆战队和补给扣除回执", deployments.execute("A", formation, "MUSTER.50", registered));
                deployments.advance();
                world.claim("A", ledger, "COMMODITY");
                deployments.advance();
                var soldiers = battle.getSide(false).getUnits().stream()
                        .filter(unit -> unit.getFleet() == CoopGuestMirrorHandle.current("A")).findFirst().orElseThrow();
                assertEquals(50, soldiers.getMarines());
                var beforeReconnect = soldiers.getFleet();
                world.place("A", world.ilm.location);
                assertNotSame(beforeReconnect, CoopGuestMirrorHandle.current("A"));
                var reopened = new GuestTutorialDialog(world, "A", world.ilm);
                reopened.rows(resumed.cards("A"));
                assertTrue(reopened.execute("coopNexGroundTutorialMenu", "tutorialMenu"));
                assertEquals(Set.of("coopNexTutorial.help"), reopened.options);
                assertTrue(reopened.execute("coopNexGroundTutorialHelp", "help"));
                assertTrue(reopened.text.stream().anyMatch(line -> line.contains("每天一回合") && line.contains("撤军")));
                assertTrue(reopened.writes.stream().noneMatch(message -> "ACT".equals(CoopJson.parseObject(message.payloadJson()).get("kind"))));
                var spectator = new GuestTutorialDialog(world, "C", world.ilm);
                spectator.rows(resumed.cards("C"));
                assertFalse(spectator.execute("coopNexGroundTutorialMenu", "tutorialMenu"));
                assertTrue(spectator.options.isEmpty());
                battle.getSide(!victory).getDamageDealtMod().modifyMult("training-force-strength", 5f);
                for (int round = 0; round < 12 && battle.getOutcome() == null; round++) {
                    battle.advance(1.1f);
                    deployments.advance();
                }
                assertSame(CoopGuestMirrorHandle.current("A"), soldiers.getFleet());
                if (!victory) {
                    assertLostDefence(world, resumed, mission, battle, ledger);
                    return;
                }
                assertEquals(GroundBattleIntel.BattleOutcome.DEFENDER_VICTORY, battle.getOutcome());
                assertEquals(GroundBattleTutorial.Stage.TALK_TO_CONTACT_AFTER, mission.getCurrentStage());
                var rest = ledger.pending("A").stream().filter(effect -> Commodities.MARINES.equals(effect.item())).findFirst().orElseThrow();
                assertTrue(rest.quantity() > 0 && rest.quantity() <= 50);
                world.claim("A", ledger, "COMMODITY");
                assertEquals(110 + rest.quantity(), CoopGuestMirrorHandle.current("A").getCargo().getMarines());

                resumed.release();
                var cold = world.tasks(new CareerTransfers(world.save, "H"));
                var report = tutorialAction(cold, "A", "finish");
                assertTrue(cold.execute("C", report, "finish").contains("变化"));
                var returnToRoss = new GuestTutorialDialog(world, "A", world.ilm);
                returnToRoss.rows(cold.cards("A"));
                assertTrue(returnToRoss.execute("coopNexGroundTutorialMenu", "tutorialMenu"));
                assertEquals(Set.of("coopNexTutorial.finish"), returnToRoss.options);
                assertEquals("防守结果已提交", returnToRoss.choose("coopNexGroundTutorialFinish", "finish", report,
                        choice -> cold.execute("A", report, choice)));
                assertEquals(GroundBattleTutorial.Stage.COMPLETED, mission.getCurrentStage());
                int bounty = ((Number) terms.get("credits")).intValue();
                world.claim("A", ledger, "CREDITS");
                assertEquals(1000 + bounty, CoopGuestMirrorHandle.current("A").getCargo().getCredits().get());
                assertTrue(cold.execute("A", report, "finish").contains("变化"));
                assertTrue(world.globals.getBoolean("$nex_gbTut_missionCompleted"));
                for (String other : List.of("H", "B", "C")) assertTrue(ledger.pending(other).isEmpty());
            }
        }
    }

    private static void assertLostDefence(World world, NexPrivateMissions before, GroundBattleTutorial mission, GroundBattleIntel battle,
                                          CareerTransfers ledger) {
        assertEquals(GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY, battle.getOutcome());
        assertEquals(GroundBattleTutorial.Stage.FAILED, mission.getCurrentStage());
        assertEquals(Factions.PIRATES, world.ilm.market.getFactionId());
        assertEquals(false, mission.getResult().success);
        before.release();
        var cold = world.tasks(new CareerTransfers(world.save, "H"));
        cold.advance();
        cold.advance();
        assertTrue(cold.cards("A").stream().anyMatch(row -> "原生防守失败".equals(row.state())));
        assertTrue(cold.cards("A").stream().noneMatch(row -> row.choices().stream().anyMatch(choice -> "finish".equals(choice.id()))));
        assertTrue(ledger.pending("A").stream().noneMatch(effect -> "CREDITS".equals(effect.kind())));
        var survivors = ledger.pending("A").stream().filter(effect -> Commodities.MARINES.equals(effect.item())).toList();
        int returned = survivors.stream().mapToInt(CareerTransfers.Effect::quantity).sum();
        assertTrue(returned >= 0 && returned < 50);
        if (returned > 0) world.claim("A", ledger, "COMMODITY");
        assertEquals(110 + returned, CoopGuestMirrorHandle.current("A").getCargo().getMarines());
        assertEquals(1000, CoopGuestMirrorHandle.current("A").getCargo().getCredits().get());
        var reopened = new GuestTutorialDialog(world, "A", world.ilm);
        reopened.rows(cold.cards("A"));
        assertFalse(reopened.execute("coopNexGroundTutorialMenu", "tutorialMenu"));
        assertTrue(reopened.options.isEmpty());
        for (String other : List.of("H", "B", "C")) assertTrue(ledger.pending(other).isEmpty());
    }

    private static CareerBoard.Card tutorialAction(NexPrivateMissions missions, String player, String action) {
        return missions.cards(player).stream().filter(row -> "ilm".equals(row.target()) && row.choices().stream()
                .anyMatch(choice -> action.equals(choice.id()))).findFirst().orElseThrow();
    }

    private static final class GuestTutorialDialog {
        final World world;
        final String actor;
        final CareerChannel channel;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final List<CoopMessages.Message> writes = new ArrayList<>();
        final List<String> text = new ArrayList<>();
        final Set<String> options = new HashSet<>();

        GuestTutorialDialog(World world, String actor, Port port) {
            this.world = world;
            this.actor = actor;
            var save = world.clientSaves.computeIfAbsent(actor, id -> new HashMap<>());
            var dock = memory(new HashMap<>(Map.of("$tradeMode", "OPEN")));
            var target = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getMarket" -> port.market;
                case "getMemoryWithoutUpdate" -> dock;
                default -> null;
            });
            var ruleDialog = java.lang.reflect.Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class}, (p, method, args) -> null);
            var buttons = proxy(OptionPanelAPI.class, (name, args) -> {
                if ("addOption".equals(name)) options.add(args[1].toString());
                return null;
            });
            var lines = proxy(TextPanelAPI.class, (name, args) -> {
                if ("addPara".equals(name)) text.add(args[0].toString());
                return null;
            });
            dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> target;
                case "getPlugin" -> ruleDialog;
                case "getOptionPanel" -> buttons;
                case "getTextPanel" -> lines;
                default -> null;
            });
            var fixture = CareerEngineFixture.sector(save, new ArrayList<>());
            var ui = proxy(CampaignUIAPI.class, (name, args) -> "getCurrentInteractionDialog".equals(name) ? dialog : null);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getIntelManager" -> fixture.getIntelManager();
                case "getListenerManager" -> fixture.getListenerManager();
                case "getMemoryWithoutUpdate", "getMemory", "getPlayerMemoryWithoutUpdate" -> fixture.getMemoryWithoutUpdate();
                case "getPlayerFleet" -> CoopGuestMirrorHandle.current(actor);
                case "getPlayerStats" -> world.sector.getPlayerStats();
                case "getCampaignUI" -> ui;
                case "getEconomy" -> world.sector.getEconomy();
                case "getCharacterData" -> world.sector.getCharacterData();
                case "getAllLocations", "getStarSystems", "getScripts" -> List.of();
                default -> null;
            });
            var session = new CoopSessionState();
            session.startGuest(actor);
            session.adoptLocalPlayerId(actor);
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("H", "Host"));
            session.guestAcceptHandshake("room", "lease-" + actor);
            session.recordSeedLock(1, "seed", "fingerprint");
            session.releaseLobby();
            var sequence = new AtomicLong();
            var transport = proxy(CoopMessageTransport.class, (name, args) -> switch (name) {
                case "role" -> CoopConnectionRole.GUEST;
                case "isConnected", "isPeerConnected" -> true;
                case "nextSeq" -> sequence.incrementAndGet();
                case "sendToPeerIfConnected" -> { writes.add((CoopMessages.Message) args[1]); yield true; }
                default -> null;
            });
            channel = new CareerChannel(transport, session, () -> 10_000L, () -> true, () -> sector);
        }

        void rows(List<CareerBoard.Card> rows) {
            var page = new CareerBoardPages.Publisher().reply(actor, Map.of("view", "", "cursor", 0L), () -> rows);
            var notice = new HashMap<>(page);
            notice.put("kind", "PAGE");
            notice.put("lease", "room|lease-" + actor);
            Global.setSector(sector);
            try {
                channel.handle(CoopMessages.career("room", 1, 10_000, coop.compat.CoopNexCommandLedger.json(notice)).withSenderId("H"));
                assertTrue(channel.cards().containsAll(rows));
                CoopCareerIntel.attach(sector, channel);
            } finally {
                Global.setSector(world.sector);
            }
        }

        boolean execute(String rule, String action) {
            Global.setSector(sector);
            try {
                return new CoopNexMarketInvasion().execute(rule, dialog, List.of(new Token(action, TokenType.LITERAL)), Map.of());
            } finally {
                Global.setSector(world.sector);
            }
        }

        String choose(String rule, String action, CareerBoard.Card expected, Function<String, String> authority) {
            assertTrue(execute(rule, action));
            var command = writes.stream().map(message -> CoopJson.parseObject(message.payloadJson()))
                    .filter(body -> "ACT".equals(body.get("kind")) && expected.id().equals(body.get("id")))
                    .findFirst().orElseThrow(() -> new AssertionError(text));
            assertEquals("room|lease-" + actor, command.get("lease"));
            assertEquals(expected.revision(), command.get("revision"));
            String result = authority.apply((String) command.get("choice"));
            var receipt = Map.of("kind", "ACK", "lease", "room|lease-" + actor, "request", command.get("request"), "result", result);
            Global.setSector(sector);
            try {
                channel.handle(CoopMessages.career("room", 2, 10_000, coop.compat.CoopNexCommandLedger.json(receipt)).withSenderId("H"));
            } finally {
                Global.setSector(world.sector);
            }
            return result;
        }
    }

    private static final class World implements AutoCloseable {
        final Map<String, Object> save = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI globals = memory(new HashMap<>());
        final Map<String, FactionAPI> factions = new HashMap<>();
        final Map<String, PersonAPI> people = new HashMap<>();
        final Map<String, LocationAPI> positions = new HashMap<>();
        final Map<String, CargoAPI> holds = new HashMap<>();
        final Map<String, Map<String, Object>> clientSaves = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> scripts = new ArrayList<>();
        final Port ilm;
        final Port inn;
        final SectorAPI sector;
        final InteractionDialogAPI bar;
        final NexFactionConfig previousFactionConfig;
        final boolean previouslyVictoryEnabled;
        int peopleMade;
        CampaignFleetAPI local;

        World(boolean losingScenario) throws Exception {
            var definitions = new JSONObject(Map.of("events", new JSONArray(), "builtInFactions", new JSONArray(),
                    "industries", new JSONObject(), "conditions", new JSONObject(), "abilities", new JSONObject(),
                    "unitTypes", new JSONObject(), "plugins", new JSONObject(), "natoAlphabet", new JSONArray()))
                    .put("namesByAlignment", new JSONObject()).put("prefixes", new JSONObject().put("common", new JSONArray()))
                    .put("staticNames", new JSONObject()).put("milestones", new JSONObject());
            var missionSpec = new java.util.concurrent.atomic.AtomicReference<PersonMissionSpec>();
            var versions = Map.of("nexerelin", "0.12.2d", "lw_lazylib", "3.0.0", "MagicLib", "1.5.6");
            var mods = proxy(ModManagerAPI.class, (name, args) -> switch (name) {
                case "isModEnabled" -> versions.containsKey(args[0]);
                case "getModSpec" -> proxy(ModSpecAPI.class, (key, values) -> "getVersion".equals(key) ? versions.get(args[0]) : null);
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getMergedJSONForMod", "loadJSON" -> definitions;
                case "getJSONArray" -> new JSONArray();
                case "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getAllBarEventSpecs" -> List.of();
                case "getMissionSpec" -> "nex_gbTut".equals(args[0]) ? missionSpec.get() : null;
                case "getInstanceOfScript" -> GroundBattleTutorial.class.getName().equals(args[0]) ? new GroundBattleTutorial() : null;
                case "getString" -> args[args.length - 1];
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getModManager" -> mods;
                case "getFloat" -> 1f;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            missionSpec.set(new PersonMissionSpec(new JSONObject().put("mission id", "nex_gbTut")
                    .put("plugin", GroundBattleTutorial.class.getName())));
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> switch (name) {
                case "createMemory" -> memory(new HashMap<>());
                case "createPerson" -> person("generated-" + (++peopleMade), Factions.INDEPENDENT);
                default -> null;
            }));
            for (String id : List.of(Factions.PLAYER, Factions.PERSEAN, Factions.PIRATES, Factions.INDEPENDENT, Factions.MERCENARY)) {
                var flags = memory(new HashMap<>());
                factions.put(id, proxy(FactionAPI.class, (name, args) -> switch (name) {
                    case "getId", "getDisplayName" -> id;
                    case "getMemory", "getMemoryWithoutUpdate" -> flags;
                    case "getApproximateMaxFPPerFleet" -> 100f;
                    case "createRandomPerson" -> person("generated-" + (++peopleMade), id);
                    default -> null;
                }));
            }
            ilm = new Port("ilm", new Vector2f(), Factions.INDEPENDENT, factions);
            inn = new Port("inn", new Vector2f(100_000, 0), Factions.INDEPENDENT, factions);
            var hideout = new Port("pirate-holdings", new Vector2f(200_000, 0), Factions.PIRATES, factions);
            if (losingScenario) ilm.market.getMemoryWithoutUpdate().set(ExerelinConstants.MEMKEY_MARKET_STARTING_FACTION, Factions.PIRATES);
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> Map.of("ilm", ilm.market, "inn", inn.market, "pirate-holdings", hideout.market).get(args[0]);
                case "getMarketsCopy" -> List.of(ilm.market, inn.market, hideout.market);
                case "getMarketsWithSameGroup" -> List.of(ilm.market);
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "getIntel" -> args == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                case "hasIntel" -> intel.contains(args[0]);
                default -> null;
            });
            var important = proxy(ImportantPeopleAPI.class, (name, args) -> switch (name) {
                case "addPerson" -> { var person = (PersonAPI) args[0]; people.put(person.getId(), person); yield null; }
                case "getPerson" -> people.get(args[0]);
                default -> null;
            });
            var registered = new ArrayList<>();
            var listeners = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
                case "addListener" -> { registered.add(args[0]); yield null; }
                case "removeListener" -> { registered.remove(args[0]); yield null; }
                case "hasListener" -> registered.contains(args[0]);
                case "getListeners" -> registered.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            var plugins = proxy(GenericPluginManagerAPI.class, (name, args) -> null);
            var ui = proxy(CampaignUIAPI.class, (name, args) -> null);
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "getTimestamp" -> 1L;
                case "getCycle" -> 207;
                case "getMonth" -> 4;
                case "convertToDays" -> args[0];
                default -> null;
            });
            var host = vessel("H", inn.location, new Vector2f(50000, 0));
            local = host;
            var player = person("host-captain", Factions.PLAYER);
            var character = proxy(CharacterDataAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate", "getMemory" -> globals;
                case "getPerson" -> player;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate", "getMemory", "getPlayerMemoryWithoutUpdate" -> globals;
                case "getEconomy" -> economy;
                case "getIntelManager" -> manager;
                case "getCampaignUI" -> ui;
                case "getAllFactions" -> List.copyOf(factions.values());
                case "getFaction" -> factions.get(args[0]);
                case "getPlayerFleet" -> local;
                case "getPlayerPerson" -> player;
                case "getPlayerStats" -> player.getStats();
                case "getPlayerFaction" -> factions.get(Factions.PLAYER);
                case "getCharacterData" -> character;
                case "getListenerManager" -> listeners;
                case "getGenericPlugins" -> plugins;
                case "getImportantPeople" -> important;
                case "getClock" -> clock;
                case "getScripts" -> List.copyOf(scripts);
                case "addScript" -> { scripts.add(args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            previousFactionConfig = NexConfig.defaultConfig;
            if (previousFactionConfig == null) NexConfig.defaultConfig = new NexFactionConfig(Factions.NEUTRAL);
            previouslyVictoryEnabled = NexConfig.enableVictory;
            NexConfig.enableVictory = false;
            var leagueFactions = SectorManager.class.getDeclaredField("liveFactionIds");
            leagueFactions.setAccessible(true);
            leagueFactions.set(SectorManager.create(), Set.of(Factions.PERSEAN, Factions.INDEPENDENT, Factions.PIRATES));
            if (losingScenario) {
                AllianceManager.create();
                DiplomacyManager.create();
            }
            new BarEventManager();
            globals.set("$daysSinceStart", 500f);
            place("A", inn.location);
            place("B", inn.location);
            var barAgent = person("existing-bar-agent", Factions.PERSEAN);
            barAgent.setRankId(Ranks.AGENT);
            var barTarget = proxy(SectorEntityToken.class, (name, args) -> "getActivePerson".equals(name) ? barAgent : null);
            var options = proxy(OptionPanelAPI.class, (name, args) -> "hasOption".equals(name) && "nex_gbTut_barEventAccept".equals(args[0]));
            bar = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> barTarget;
                case "getOptionPanel" -> options;
                default -> null;
            });
        }

        NexPrivateMissions tasks(CareerTransfers ledger) {
            var seats = Map.of("H", "Host", "A", "Alpha", "B", "Bravo", "C", "Charlie");
            return new NexPrivateMissions(sector, "H", ledger, this::docked, () -> seats,
                    new NexGuestInvasions(sector, "H", ledger), seats::containsKey, () -> 100L, () -> 1000L);
        }

        boolean docked(String actor, String market) {
            return ("A".equals(actor) || "B".equals(actor)) && positions.get(actor) != null
                    && (("inn".equals(market) && positions.get(actor) == inn.location) || ("ilm".equals(market) && positions.get(actor) == ilm.location));
        }

        void place(String actor, LocationAPI location) {
            positions.put(actor, location);
            CoopGuestMirrorHandle.publish(actor, vessel(actor, location, new Vector2f()));
        }

        void claim(String actor, CareerTransfers ledger, String kind) {
            var effects = ledger.pending(actor).stream().filter(effect -> kind.equals(effect.kind())).toList();
            assertFalse(effects.isEmpty());
            var client = clientSaves.computeIfAbsent(actor, id -> new HashMap<>());
            var prior = local;
            local = CoopGuestMirrorHandle.current(actor);
            try {
                for (var effect : effects) {
                    assertEquals("APPLIED", new CareerTransfers(client, actor).apply(actor, effect, local));
                    assertEquals("APPLIED", new CareerTransfers(client, actor).apply(actor, effect, local));
                    ledger.acknowledge(actor, effect.id(), "APPLIED");
                }
            } finally {
                local = prior;
            }
        }

        PersonAPI person(String id, String faction) {
            var state = new HashMap<String, Object>(Map.of("Id", id, "Faction", faction, "Importance", PersonImportance.MEDIUM,
                    "RankId", Ranks.AGENT, "PostId", Ranks.POST_AGENT));
            var flags = memory(new HashMap<>());
            var name = new FullName(id, "Captain", FullName.Gender.MALE);
            var relationship = proxy(RelationshipAPI.class, (method, args) -> "getRel".equals(method) ? .2f : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> "getLevel".equals(method) ? 6 : null);
            return proxy(PersonAPI.class, (method, args) -> {
                if (method.startsWith("set")) { state.put(method.substring(3), args[0]); return null; }
                return switch (method) {
                    case "getFaction" -> factions.get(state.get("Faction"));
                    case "getMemoryWithoutUpdate", "getMemory" -> flags;
                    case "getName" -> name;
                    case "getNameString" -> name.getFirst() + " " + name.getLast();
                    case "getGender" -> FullName.Gender.MALE;
                    case "getRelToPlayer" -> relationship;
                    case "getStats" -> stats;
                    case "getPortraitSprite" -> "graphics/portraits/portrait_league06.png";
                    default -> state.get(method.substring(3));
                };
            });
        }

        private CampaignFleetAPI vessel(String actor, LocationAPI location, Vector2f coordinates) {
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> List.of());
            var cargo = holds.computeIfAbsent(actor, id -> cargo());
            var dynamic = dynamicStats();
            var stats = proxy(MutableFleetStatsAPI.class, (name, args) -> name.equals("getDynamic") ? dynamic : null);
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> actor + "-" + System.identityHashCode(coordinates);
                case "getContainingLocation" -> location;
                case "getLocation" -> coordinates;
                case "getLocationInHyperspace" -> location == ilm.location ? new Vector2f() : new Vector2f(100_000, 0);
                case "getFleetData" -> fleetData;
                case "getCargo" -> cargo;
                case "getStats" -> stats;
                case "isAlive" -> true;
                default -> null;
            });
        }

        private static CargoAPI cargo() {
            var credits = new MutableValue(1000);
            var stock = new HashMap<>(Map.of(Commodities.MARINES, 120f, Commodities.SUPPLIES, 100f));
            return proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getMarines" -> stock.get(Commodities.MARINES).intValue();
                case "getSupplies" -> stock.get(Commodities.SUPPLIES);
                case "getCommodityQuantity" -> stock.getOrDefault(args[0], 0f);
                case "getCredits" -> credits;
                case "addCommodity", "removeCommodity" -> {
                    float amount = ((Number) args[1]).floatValue();
                    stock.merge((String) args[0], name.equals("addCommodity") ? amount : -amount, Float::sum);
                    yield null;
                }
                default -> null;
            });
        }

        @Override public void close() {
            NexConfig.defaultConfig = previousFactionConfig;
            NexConfig.enableVictory = previouslyVictoryEnabled;
        }
    }

    private static final class Port {
        final StarSystemAPI location;
        final MarketAPI market;
        final PlanetAPI planet;
        final List<PersonAPI> contacts = new ArrayList<>();

        Port(String id, Vector2f hyperspace, String initial, Map<String, FactionAPI> factions) {
            var flags = memory(new HashMap<>());
            flags.set(ColonyManager.MEMORY_KEY_WANT_FREE_PORT, false);
            var holder = new java.util.concurrent.atomic.AtomicReference<>(initial);
            location = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "system-" + id;
                case "getLocation" -> hyperspace;
                case "getFleets", "getPlanets", "getAsteroids", "getCustomEntities", "getEntitiesWithTag", "getAllEntities" -> List.of();
                default -> null;
            });
            var comm = proxy(CommDirectoryAPI.class, (name, args) -> "getEntriesCopy".equals(name) ? List.of() : null);
            var point = new java.util.concurrent.atomic.AtomicReference<PlanetAPI>();
            var stability = new MutableStatWithTempMods(7f);
            var income = new MutableStat(1f);
            var tariff = new MutableStat(.3f);
            var dynamic = dynamicStats();
            var stats = proxy(MutableMarketStatsAPI.class, (name, args) -> name.equals("getDynamic") ? dynamic : null);
            var commodity = proxy(CommodityOnMarketAPI.class, (name, args) -> null);
            var spec = proxy(IndustrySpecAPI.class, (name, args) -> "getTags".equals(name) ? Set.of() : null);
            var industry = proxy(Industry.class, (name, args) -> switch (name) {
                case "getId", "getCurrentName" -> "civil_hub";
                case "getSpec" -> spec;
                default -> null;
            });
            var unrest = new RecentUnrest();
            var unrestCondition = proxy(com.fs.starfarer.api.campaign.econ.MarketConditionAPI.class,
                    (name, args) -> "getPlugin".equals(name) ? unrest : null);
            var submarkets = new HashMap<String, SubmarketAPI>();
            market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getSize" -> 4;
                case "getFaction" -> factions.get(holder.get());
                case "getFactionId" -> holder.get();
                case "setFactionId" -> { holder.set((String) args[0]); yield null; }
                case "getContainingLocation", "getStarSystem" -> location;
                case "getMemoryWithoutUpdate", "getMemory" -> flags;
                case "getPlanetEntity", "getPrimaryEntity" -> point.get();
                case "getConnectedEntities" -> new HashSet<>(Set.of(point.get()));
                case "getPeopleCopy" -> List.copyOf(contacts);
                case "getStability" -> stability;
                case "getIncomeMult" -> income;
                case "getTariff" -> tariff;
                case "getStabilityValue" -> stability.getModifiedValue();
                case "getStats" -> stats;
                case "getCommodityData" -> commodity;
                case "getAllCommodities", "getConditions" -> List.of();
                case "getCondition" -> Conditions.RECENT_UNREST.equals(args[0]) ? unrestCondition : null;
                case "getIndustries" -> List.of(industry);
                case "getIndustry" -> "civil_hub".equals(args[0]) ? industry : null;
                case "addPerson" -> { var person = (PersonAPI) args[0]; contacts.add(person); person.setMarket(marketReference()); yield null; }
                case "getCommDirectory" -> comm;
                case "getSubmarketsCopy" -> List.copyOf(submarkets.values());
                case "getSubmarket" -> submarkets.get(args[0]);
                case "hasSubmarket" -> submarkets.containsKey(args[0]);
                case "addSubmarket" -> {
                    String key = (String) args[0];
                    submarkets.put(key, proxy(SubmarketAPI.class, (field, values) -> switch (field) {
                        case "getSpecId" -> key;
                        case "getPlugin" -> proxy(SubmarketPlugin.class, (method, params) -> null);
                        default -> null;
                    }));
                    yield null;
                }
                case "isInEconomy" -> true;
                default -> null;
            });
            var local = memory(new HashMap<>());
            planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> hyperspace;
                case "getFaction" -> factions.get(holder.get());
                case "getContainingLocation", "getStarSystem" -> location;
                case "getMemoryWithoutUpdate", "getMemory" -> local;
                case "getMarket" -> market;
                default -> null;
            });
            point.set(planet);
        }

        private MarketAPI marketReference() { return market; }
    }

    private static DynamicStatsAPI dynamicStats() {
        var bonuses = new HashMap<String, StatBonus>();
        var scalars = new HashMap<String, MutableStat>();
        return proxy(DynamicStatsAPI.class, (method, args) -> switch (method) {
            case "getMod" -> bonuses.computeIfAbsent((String) args[0], id -> new StatBonus());
            case "getStat" -> scalars.computeIfAbsent((String) args[0], id -> new MutableStat(1));
            default -> null;
        });
    }

    static final class GroundDefinitions implements AutoCloseable {
        final List<String> alphabet = List.copyOf(GBDataManager.NATO_ALPHABET);
        final List<String> plugins = List.copyOf(GBDataManager.getPlugins());
        final List<GroundUnitDef> types = List.copyOf(GroundUnitDef.getUNIT_DEFS());
        final Map<String, GroundUnitDef> byId = Map.copyOf(GroundUnitDef.getUNIT_DEFS_BY_ID());

        GroundDefinitions() {
            this(true);
        }

        GroundDefinitions(boolean includeGeneral) {
            if (alphabet.size() < 26) {
                GBDataManager.NATO_ALPHABET.clear();
                for (int index = 0; index < 26; index++) GBDataManager.NATO_ALPHABET.add("Company " + (index + 1));
            }
            if (includeGeneral && !plugins.contains(GeneralPlugin.class.getName())) GBDataManager.getPlugins().add(GeneralPlugin.class.getName());
            define(GroundUnitDef.MARINE, GroundUnit.ForceType.MARINE, Commodities.MARINES, 1f, 1f);
            define(GroundUnitDef.MILITIA, GroundUnit.ForceType.MILITIA, Commodities.CREW, .6f, 1f);
            define(GroundUnitDef.REBEL, GroundUnit.ForceType.REBEL, Commodities.CREW, .6f, 1f);
            define(GroundUnitDef.HEAVY, GroundUnit.ForceType.HEAVY, Commodities.MARINES, 2f, 1f / 6f);
        }

        private static void define(String id, GroundUnit.ForceType force, String commodity, float strength, float size) {
            var unit = new GroundUnitDef(id, id, force);
            unit.pluginClass = GroundUnitPlugin.class.getName();
            unit.personnel = new GroundUnitDef.GroundUnitCommodity(commodity, null, 1);
            unit.strength = strength;
            unit.unitSizeMult = size;
            unit.offensiveStrMult = unit.damageTakenMult = unit.moraleMult = unit.crampedStrMult = unit.dropCostMult = 1;
            if (GroundUnitDef.MILITIA.equals(id)) unit.tags.add(GroundUnitDef.TAG_MILITIA);
            if (GroundUnitDef.HEAVY.equals(id)) unit.equipment = new GroundUnitDef.GroundUnitCommodity(Commodities.HAND_WEAPONS, null, 1);
            GroundUnitDef.addUnitDef(unit);
        }

        @Override public void close() {
            GBDataManager.NATO_ALPHABET.clear();
            GBDataManager.NATO_ALPHABET.addAll(alphabet);
            GBDataManager.getPlugins().clear();
            GBDataManager.getPlugins().addAll(plugins);
            GroundUnitDef.getUNIT_DEFS().clear();
            GroundUnitDef.getUNIT_DEFS().addAll(types);
            GroundUnitDef.getUNIT_DEFS_BY_ID().clear();
            GroundUnitDef.getUNIT_DEFS_BY_ID().putAll(byId);
        }
    }
}
