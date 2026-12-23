package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.diplomacy.DiplomacyTraits;
import exerelin.campaign.intel.diplomacy.CeasefirePromptIntel;
import exerelin.campaign.intel.diplomacy.DiplomacyIntel;
import exerelin.campaign.intel.diplomacy.InterventionIntel;
import exerelin.utilities.NexConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexTimedDiplomacyTest {
    static final String RECIPIENT = Factions.HEGEMONY;
    static final String SPONSOR = Factions.TRITACHYON;
    static final String FRIEND = Factions.PERSEAN;
    static final String OTHER = Factions.DIKTAT;

    @Test void matchingGuestAnswersTheOriginalOffersAndAnUnrelatedGuestCannot() throws Exception {
        try (var f = new Fixture()) {
            f.relate(RECIPIENT, SPONSOR, -.85f);
            f.relate(RECIPIENT, FRIEND, -.95f);
            var ceasefire = new CeasefirePromptIntel(SPONSOR, false);
            ceasefire.init();
            var ceasefireCard = f.card("A", "停火或和平提案");
            assertEquals(List.of("accept", "reject"), choices(ceasefireCard));
            assertTrue(f.board.cards("B").isEmpty());
            assertEquals("这份提案不属于本人势力", f.board.act("B", ceasefireCard, "accept"));
            assertEquals(0, ceasefire.getState());
            f.commission("B", RECIPIENT);
            assertEquals(List.of("yes", "no"), choices(f.card("A", "停火或和平提案")));
            assertEquals("这份提案不属于本人势力", f.board.act("A", ceasefireCard, "accept"));
            f.commission("B", OTHER);

            f.room.remove("A");
            assertEquals("这份提案不属于本人势力", f.board.act("A", ceasefireCard, "accept"));
            f.room.put("A", "Guest A");
            f.reload();
            assertEquals(ceasefireCard.id(), f.card("A", "停火或和平提案").id());
            assertEquals("本人已答复原生提案", f.board.act("A", ceasefireCard, "accept"));
            assertEquals(1, ceasefire.getState());
            assertFalse(f.factions.get(RECIPIENT).isHostileTo(SPONSOR));
            assertTrue(f.factions.get(RECIPIENT).isHostileTo(FRIEND));
            assertEquals(1, f.nativeEvents());
            assertEquals("提案已到期或结案", f.board.act("A", ceasefireCard, "accept"));

            var intervention = new InterventionIntel(null, SPONSOR, RECIPIENT, FRIEND);
            intervention.init();
            var interventionCard = f.card("A", "外交干预");
            f.commissions.remove("A");
            assertEquals("这份提案不属于本人势力", f.board.act("A", interventionCard, "reject"));
            f.commission("A", RECIPIENT);
            assertNotEquals(interventionCard.revision(), f.card("A", "外交干预").revision());
            assertEquals("这份提案不属于本人势力", f.board.act("B", interventionCard, "reject"));
            assertEquals("本人已答复原生提案", f.board.act("A", f.card("A", "外交干预"), "reject"));
            assertEquals(-1, intervention.getState());
            assertNotNull(intervention.getDiploEvent());
            assertTrue(f.factions.get(RECIPIENT).isHostileTo(SPONSOR));
            assertEquals(0, f.factions.get(OTHER).getRelationship(SPONSOR));
            assertEquals(2, f.nativeEvents());
        }
    }

    @Test void nativeDeadlineSurvivesReloadAndAnOldCeasefireCannotFollowAChangedCommission() throws Exception {
        try (var f = new Fixture()) {
            f.relate(RECIPIENT, SPONSOR, -.85f);
            f.relate(RECIPIENT, FRIEND, -.95f);
            var offer = new InterventionIntel(null, SPONSOR, RECIPIENT, FRIEND);
            offer.init();
            var card = f.card("A", "外交干预");
            offer.advance(offer.getStrategicActionDaysRemaining() / 2f);
            float remaining = offer.getStrategicActionDaysRemaining();
            f.reload();
            assertEquals(card.id(), f.card("A", "外交干预").id());
            assertEquals(remaining, offer.getStrategicActionDaysRemaining());
            NexConfig.acceptCeasefiresOnTimeout = true;
            offer.advance(remaining + .1f);
            f.reload();
            assertEquals(1, offer.getState());
            assertFalse(f.factions.get(RECIPIENT).isHostileTo(FRIEND));
            assertTrue(f.factions.get(RECIPIENT).isHostileTo(SPONSOR));
            assertTrue(f.board.cards("A").stream().anyMatch(c -> "按原规则到期后接受".equals(c.state())));
            assertEquals("提案已到期或结案", f.board.act("A", card, "reject"));

            var obsolete = new CeasefirePromptIntel(SPONSOR, false);
            obsolete.init();
            var oldCard = f.card("A", "停火或和平提案");
            f.relate(OTHER, SPONSOR, -.85f);
            f.hostMemory.put(MemFlags.FCM_FACTION, OTHER);
            assertEquals("提案条件已经变化", f.board.act("A", oldCard, "accept"));
            f.reload();
            assertTrue(obsolete.isEnding());
            assertTrue(f.board.cards("B").stream().noneMatch(c -> choices(c).contains("accept")));
            assertTrue(f.factions.get(RECIPIENT).isHostileTo(SPONSOR));
            assertTrue(f.factions.get(OTHER).isHostileTo(SPONSOR));

            var newOffer = new CeasefirePromptIntel(SPONSOR, false);
            newOffer.init();
            var current = f.card("B", "停火或和平提案");
            assertNotEquals(oldCard.id(), current.id());
            f.relate(Factions.PLAYER, SPONSOR, -.85f);
            NexConfig.acceptCeasefiresOnTimeout = false;
            newOffer.advance(newOffer.getStrategicActionDaysRemaining() + .1f);
            f.reload();
            assertEquals(-1, newOffer.getState());
            assertTrue(f.factions.get(OTHER).isHostileTo(SPONSOR));
            assertTrue(f.board.cards("B").stream().anyMatch(c -> "按原规则到期后拒绝".equals(c.state())));
            assertEquals("提案已到期或结案", f.board.act("B", current, "accept"));
            assertEquals(1, f.nativeEvents());
        }
    }

    @Test void nativeCompletionWithoutTheOriginalRelationChangeStaysUnderReview() throws Exception {
        try (var f = new Fixture()) {
            f.relate(RECIPIENT, SPONSOR, -.85f);
            f.marketsAvailable = false;
            var offer = new CeasefirePromptIntel(SPONSOR, false);
            offer.init();
            assertEquals("原生决定待核对", f.board.act("A", f.card("A", "停火或和平提案"), "accept"));
            assertEquals(1, offer.getState());
            assertTrue(f.factions.get(RECIPIENT).isHostileTo(SPONSOR));
            f.reload();
            assertTrue(f.board.cards("A").stream().anyMatch(c -> "原生外交结果待核对".equals(c.state())));
            assertEquals(0, f.nativeEvents());
        }
    }

    private static List<String> choices(CareerBoard.Card card) {
        return card.choices().stream().map(CareerBoard.Choice::id).toList();
    }

    static final class Fixture implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final SoundPlayerAPI previousSound = Global.getSoundPlayer();
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Object> hostMemory = new HashMap<>(Map.of(MemFlags.FCM_FACTION, RECIPIENT));
        final Map<String, String> room = new HashMap<>(Map.of("H", "Host", "A", "Guest A", "B", "Guest B"));
        final Map<String, String> commissions = CareerBoard.table(save, "commissions");
        final Map<String, FactionAPI> factions = new LinkedHashMap<>();
        final Map<String, MarketAPI> markets = new LinkedHashMap<>();
        final Map<String, Float> relations = new HashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final Map<String, DiplomacyManager.DiplomacyEventDef> previousEvents;
        final SectorAPI sector;
        final boolean previousRuler;
        final boolean previousTimeout;
        final boolean previousRelationSync;
        final boolean previousVictory;
        final boolean previousPopup;
        NexTimedProposals board;
        boolean marketsAvailable = true;
        int contractNumber;

        Fixture() throws Exception {
            var config = new JSONObject("""
                    {"events":[],"builtInFactions":["neutral"],"enableVictory":false,"actions":{},"milestones":{},
                     "namesByAlignment":{},"prefixes":{"common":[]},"staticNames":{},"traits":[]}
                    """);
            Global.setSettings(proxy(SettingsAPI.class, (key, args) -> switch (key) {
                case "getMergedJSONForMod", "loadJSON" -> config;
                case "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getJSONArray" -> new JSONArray();
                case "getModManager" -> proxy(ModManagerAPI.class, (name, ignored) -> null);
                case "getColor" -> Color.WHITE;
                case "getString" -> "Diplomacy";
                case "getFloat" -> switch ((String) args[0]) {
                    case "nex_tributeIncomePenalty" -> .2f;
                    case "industryRefundFraction" -> .5f;
                    case "nex_transferMarket_incomeDivisor", "nex_transferMarket_valueDivisor" -> 100_000f;
                    default -> 0f;
                };
                default -> null;
            }));
            Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (key, args) -> null));
            for (var id : List.of(Factions.PLAYER, RECIPIENT, SPONSOR, FRIEND, OTHER, Factions.NEUTRAL)) {
                factions.put(id, faction(id));
            }
            for (String id : factions.keySet()) {
                markets.put(id, proxy(MarketAPI.class, (key, args) -> switch (key) {
                    case "getFactionId", "getName", "getId" -> id;
                    case "getFaction" -> factions.get(id);
                    case "getSize" -> 4;
                    case "getPrimaryEntity" -> proxy(SectorEntityToken.class, (name, unused) -> null);
                    case "getMemoryWithoutUpdate" -> memory(new HashMap<>());
                    case "isInEconomy" -> true;
                    default -> null;
                }));
            }
            var economy = proxy(EconomyAPI.class, (key, args) -> switch (key) {
                case "getMarketsCopy" -> marketsAvailable ? new ArrayList<>(markets.values()) : List.of();
                case "getMarket" -> markets.get(args[0]);
                default -> null;
            });
            var memory = memory(hostMemory);
            var character = proxy(CharacterDataAPI.class, (key, args) -> "getMemoryWithoutUpdate".equals(key) ? memory : null);
            var intelManager = proxy(IntelManagerAPI.class, (key, args) -> switch (key) {
                case "hasIntel" -> intel.contains(args[0]);
                case "getIntel" -> intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "addIntel", "queueIntel" -> { intel.add(args[0]); yield null; }
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (key, args) -> switch (key) {
                case "getTimestamp" -> 174_000_000L;
                case "convertToDays" -> args[0];
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (key, args) -> null);
            var registered = new ArrayList<Object>();
            var listeners = proxy(ListenerManagerAPI.class, (key, args) -> switch (key) {
                case "addListener" -> { registered.add(args[0]); yield null; }
                case "removeListener" -> { registered.remove(args[0]); yield null; }
                case "getListeners" -> registered.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            sector = proxy(SectorAPI.class, (key, args) -> switch (key) {
                case "getPersistentData" -> save;
                case "getCharacterData" -> character;
                case "getMemoryWithoutUpdate" -> memory;
                case "getFaction" -> factions.get(args[0]);
                case "getAllFactions" -> new ArrayList<>(factions.values());
                case "getPlayerFaction" -> factions.get(Factions.PLAYER);
                case "getEconomy" -> economy;
                case "getIntelManager" -> intelManager;
                case "getClock" -> clock;
                case "getCampaignUI" -> ui;
                case "getListenerManager" -> listeners;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            previousRuler = NexConfig.factionRuler;
            previousTimeout = NexConfig.acceptCeasefiresOnTimeout;
            previousRelationSync = NexConfig.syncPlayerRelationsWithCommisioner;
            previousVictory = NexConfig.enableVictory;
            previousPopup = NexConfig.ceasefireNotificationPopup;
            NexConfig.factionRuler = true;
            NexConfig.enableVictory = false;
            NexConfig.syncPlayerRelationsWithCommisioner = false;
            NexConfig.ceasefireNotificationPopup = false;
            NexConfig.acceptCeasefiresOnTimeout = false;
            new NexCollectivePeaceTest.CampaignFactions().install(save, factions.keySet());
            new NexCollectivePeaceTest.CampaignDiplomacy(save);
            exerelin.campaign.AllianceManager.create();
            exerelin.campaign.diplomacy.VassalManager.create();
            previousEvents = new HashMap<>(DiplomacyManager.getEventDefsById());
            installEvent("ceasefire", .3f, .45f, RepLevel.INHOSPITABLE, null, 0);
            installEvent("declare_war", -.4f, -.3f, null, RepLevel.HOSTILE, -.1f);
            commission("A", RECIPIENT);
            commission("B", OTHER);
            reload();
        }

        void commission(String actor, String faction) {
            commissions.put(actor, new JSONObject(Map.of("faction", faction, "id", actor + "-" + ++contractNumber)).toString());
        }

        void reload() {
            board = new NexTimedProposals(sector, "H", () -> room, new CareerTransfers(save, "H"));
            board.refresh();
        }

        CareerBoard.Card card(String actor, String title) {
            board.refresh();
            return board.cards(actor).stream().filter(c -> title.equals(c.title()) && !c.choices().isEmpty())
                    .findFirst().orElseThrow();
        }

        long nativeEvents() { return intel.stream().filter(DiplomacyIntel.class::isInstance).count(); }

        void relate(String a, String b, float value) { relations.put(pair(a, b), value); }

        private String pair(String a, String b) { return a.compareTo(b) <= 0 ? a + "/" + b : b + "/" + a; }

        private float relation(String a, String b) { return relations.getOrDefault(pair(a, b), 0f); }

        private FactionAPI faction(String id) {
            var memory = memory(new HashMap<>(Map.of(DiplomacyTraits.MEM_KEY_RANDOM_TRAITS, new ArrayList<String>())));
            return proxy(FactionAPI.class, (key, args) -> switch (key) {
                case "getId", "getDisplayName", "getDisplayNameWithArticle", "getEntityNamePrefix" -> id;
                case "getMemoryWithoutUpdate" -> memory;
                case "getRelationship" -> relation(id, (String) args[0]);
                case "isPlayerFaction" -> Factions.PLAYER.equals(id);
                case "isNeutralFaction" -> Factions.NEUTRAL.equals(id);
                case "isHostileTo", "getRelationshipLevel" -> {
                    String other = args[0] instanceof FactionAPI f ? f.getId() : (String) args[0];
                    var level = RepLevel.getLevelFor(relation(id, other));
                    yield "getRelationshipLevel".equals(key) ? level : level.isAtBest(RepLevel.HOSTILE);
                }
                case "adjustRelationship" -> {
                    var other = (String) args[0];
                    relate(id, other, relation(id, other) + (Float) args[1]);
                    yield null;
                }
                case "ensureAtWorst" -> {
                    var other = (String) args[0];
                    relate(id, other, Math.max(relation(id, other), ((RepLevel) args[1]).getMin()));
                    yield null;
                }
                case "ensureAtBest" -> {
                    var other = (String) args[0];
                    relate(id, other, Math.min(relation(id, other), -.55f));
                    yield null;
                }
                default -> null;
            });
        }

        private static void installEvent(String id, float min, float max, RepLevel atWorst, RepLevel atBest, float post) {
            var event = new DiplomacyManager.DiplomacyEventDef();
            event.id = event.name = id;
            event.minRepChange = min;
            event.maxRepChange = max;
            event.repEnsureAtWorst = atWorst;
            event.repEnsureAtBest = atBest;
            event.postEnsureDelta = post;
            DiplomacyManager.getEventDefsById().put(id, event);
        }

        @Override public void close() {
            DiplomacyManager.getEventDefsById().clear();
            DiplomacyManager.getEventDefsById().putAll(previousEvents);
            NexConfig.factionRuler = previousRuler;
            NexConfig.acceptCeasefiresOnTimeout = previousTimeout;
            NexConfig.syncPlayerRelationsWithCommisioner = previousRelationSync;
            NexConfig.enableVictory = previousVictory;
            NexConfig.ceasefireNotificationPopup = previousPopup;
            Global.setSoundPlayer(previousSound);
            Global.setSettings(previousSettings);
            Global.setSector(previousSector);
        }
    }
}
