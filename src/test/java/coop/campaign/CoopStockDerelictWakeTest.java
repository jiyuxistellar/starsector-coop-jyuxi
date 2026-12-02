package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopStockDerelictExplore;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed.SDMParams;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed.SalvageDefenderModificationPluginImpl;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopEncounterRounds;
import java.awt.Color;
import java.util.*;
import org.junit.jupiter.api.Test;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopStockDerelictWakeTest {
    private static final String SITE = "probe-world-site";
    private static final String TARGET = CoopExplorationDefenders.PREFIX + SITE;
    private static final String COUNTER = SalvageGenFromSeed.DEFEATED_DERELICT_STR;

    @Test void settledExactStockProbeRetiresOnlyAfterItsNativeOrderedCounterIsApplied() {
        try (var w = new World()) {
            w.remember(true);
            assertFalse(CoopExplorationDefenders.markDefeated(w.sector, TARGET, w.defender));
            assertSame(w.defender, w.siteData.get("$defenderFleet"));
            CoopStockDerelictWake.resume(w.sector, id -> false);
            assertEquals(10f, w.counter());
            w.settle();
            CoopStockDerelictWake.resume(w.sector, id -> true);
            assertEquals(10f, w.counter());
            // Stock cleanup is finished on the original target, then the native site re-entry
            // sees !$hasDefenders and can execute its ordinary CheckSalvageSpecial rule.
            w.globalData.put(COUNTER, 20f);
            CoopStockDerelictWake.resume(w.sector, id -> false);
            CoopStockDerelictWake.resume(w.sector, id -> false);
            assertEquals(29f, w.counter());
            assertEquals(1, w.writes);
            assertEquals(1, w.scriptsRemoved);
            assertEquals(Boolean.TRUE, w.siteData.get("$defenderFleetDefeated"));
            assertFalse(w.siteData.containsKey("$defenderFleet"));
            assertFalse(w.siteData.containsKey("$hasDefenders"));
            assertEquals("ordinary-stock-special", w.siteData.get(MemFlags.SALVAGE_SPECIAL_DATA));
        }
    }

    @Test void actualStockCounterBeforeInterruptedLeaveIsReadBackWithoutAnotherIncrement() {
        try (var w = new World()) {
            w.remember(true);
            var readback = CoopStockDerelictWake.bracket(w.dialog);
            assertNotNull(readback);
            w.fleetData.clear(); // Native leave clears the actual defender's Memory before reportDefeated.
            var params = new SDMParams();
            params.entity = w.site;
            params.factionId = Factions.DERELICT;
            w.nativeCounter.reportDefeated(params, w.site, w.defender);
            assertEquals(19f, w.counter());
            // Original native callback stopped before unlinking the site from the defender.
            readback.run();
            assertSame(w.defender, w.siteData.get("$defenderFleet"));
            w.settle();
            CoopStockDerelictWake.resume(w.sector, id -> false);
            assertEquals(19f, w.counter());
            assertEquals(1, w.writes);
            assertFalse(w.siteData.containsKey("$defenderFleet"));
            assertEquals("ordinary-stock-special", w.siteData.get(MemFlags.SALVAGE_SPECIAL_DATA));
        }
    }

    @Test void interruptedPersistentCounterWriteAndLegacyRowsCannotMintOrRepeatStockProgress() {
        try (var w = new World()) {
            w.remember(true);
            w.settle();
            w.interruptCounter = true;
            CoopStockDerelictWake.resume(w.sector, id -> false);
            assertEquals(19f, w.counter());
            assertSame(w.defender, w.siteData.get("$defenderFleet"));
            CoopStockDerelictWake.resume(w.sector, id -> false);
            assertEquals(1, w.writes);
            assertFalse(w.siteData.containsKey("$defenderFleet"));
        }
        try (var w = new World()) {
            w.remember(false);
            w.settle();
            CoopStockDerelictWake.resume(w.sector, id -> false);
            assertEquals(10f, w.counter());
            assertTrue(CoopExplorationDefenders.markDefeated(w.sector, TARGET, w.defender));
        }
    }

    @Test void eachNamedMothershipDefenseAndTheSurveyShipUseOnlyTheirOwnNativeRule() {
        var matches = Map.of("sal_triggerSurveyShipDefenders", Entities.DERELICT_SURVEY_SHIP,
                "sal_triggerMothershipDefendersBoth", Entities.DERELICT_MOTHERSHIP,
                "sal_triggerMothershipDefendersOnlyDrones", Entities.DERELICT_MOTHERSHIP,
                "sal_triggerMothershipDefendersOnlyItself", Entities.DERELICT_MOTHERSHIP);
        for (var match : matches.entrySet()) {
            try (var w = new World(match.getValue(), match.getKey())) {
                w.remember(true);
                w.settle();
                CoopStockDerelictWake.resume(w.sector, id -> false);
                assertEquals(19f, w.counter(), match.getKey());
                assertFalse(w.siteData.containsKey("$defenderFleet"), match.getKey());
            }
        }
        try (var w = new World(Entities.DERELICT_MOTHERSHIP, "sal_printDefaultDefenders")) {
            var command = new CoopStockDerelictExplore();
            assertFalse(command.execute("coopStockDerelictExplore", w.dialog, Misc.tokenize("eligible"), w.scopes));
            assertSame(w.site, w.dialog.getInteractionTarget());
        }
    }

    @Test void nativeGuestMayResumeItsLocalCostsOnlyAfterMatchingTheHostsSettledCompleteRoster() {
        CoopStockDerelictWake.DelegatedReceipt exact;
        try (var host = new World()) {
            CoopEncounterRounds.seal(host.save, "round", "", "A", "A", Set.of("A", "B"), Set.of(TARGET));
            CoopEncounterRounds.confirmCasualties(host.save, "round", "A", TARGET, 9, Set.of("one", "two"));
            CoopEncounterRounds.confirmDefeat(host.save, "round", "A", TARGET, 9);
            assertNull(CoopStockDerelictWake.recordDelegatedHost(host.sector, "H", "A", "round", TARGET, Set.of("one", "two")));
            CoopEncounterRounds.settleCasualtyReturn(host.save, "round", "A", TARGET);
            CoopEncounterRounds.settleDefeatReturn(host.save, "round", "A", TARGET);
            assertNull(CoopStockDerelictWake.recordDelegatedHost(host.sector, "H", "A", "round", TARGET, Set.of("one")));
            exact = CoopStockDerelictWake.recordDelegatedHost(host.sector, "H", "A", "round", TARGET, Set.of("one", "two"));
            assertNotNull(exact);
            assertTrue(CoopStockDerelictWake.hostConfirmed(host.sector, exact));
            assertEquals(10f, host.counter());
        }
        try (var guest = new World()) {
            guest.open();
            CoopStockDerelictWake.observeDelegatedGuest(guest.sector, "H", "A", "round", Set.of("A", "B"), TARGET,
                    guest.defender, guest.dialog, Set.of("one", "two"), Set.of("one", "two"));
            guest.living.clear();
            assertEquals(List.of(exact), CoopStockDerelictWake.pendingGuest(guest.sector, "H", "A"));
            CoopStockDerelictWake.confirmGuest(guest.sector, new CoopStockDerelictWake.DelegatedReceipt(
                    "foreign-host", exact.actor(), exact.round(), exact.target(), exact.roster()));
            CoopStockDerelictWake.resumeGuest(guest.sector, id -> false, "H", "A");
            assertEquals(10f, guest.counter());
            CoopStockDerelictWake.confirmGuest(guest.sector, exact);
            CoopStockDerelictWake.resume(guest.sector, id -> false);
            assertEquals(10f, guest.counter(), "host role must not adopt a guest receipt from the same save");
            CoopStockDerelictWake.resumeGuest(guest.sector, id -> true, "H", "A");
            assertEquals(10f, guest.counter(), "active original battle hold must finish first");
            CoopStockDerelictWake.resumeGuest(guest.sector, id -> false, "H", "A");
            CoopStockDerelictWake.resumeGuest(guest.sector, id -> false, "H", "A");
            assertEquals(19f, guest.counter());
            assertEquals(1, guest.writes);
            assertTrue(CoopStockDerelictWake.pendingGuest(guest.sector, "H", "A").isEmpty());
        }
    }

    private static final class World implements AutoCloseable {
        final SectorAPI oldSector = Global.getSector();
        final SettingsAPI oldSettings = Global.getSettings();
        final FactoryAPI oldFactory = Global.getFactory();
        final Map<String, Object> save = new LinkedHashMap<>(), siteData = new HashMap<>(), fleetData = new HashMap<>();
        final Map<String, Object> globalData = new HashMap<>(Map.of(COUNTER, 10f));
        final MemoryAPI global = memory(globalData), local = memory(siteData), defenderMemory = memory(fleetData);
        final FactionAPI derelicts = proxy(FactionAPI.class, (m, a) -> m.equals("getId") ? Factions.DERELICT : null);
        final SalvageDefenderModificationPluginImpl nativeCounter = new SalvageDefenderModificationPluginImpl();
        final List<FleetMemberAPI> snapshot = List.of(member("one", 4), member("two", 5));
        final List<FleetMemberAPI> living = new ArrayList<>(snapshot);
        final CampaignFleetAPI defender;
        final CustomCampaignEntityAPI site;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final Map<String, MemoryAPI> scopes = new HashMap<>(Map.of(MemKeys.LOCAL, local));
        InteractionDialogPlugin plugin;
        SectorEntityToken target;
        int scriptsRemoved, writes;
        boolean interruptCounter;

        World() { this(Entities.DERELICT_SURVEY_PROBE, "sal_triggerProbeDefenders"); }

        World(String entityType, String ruleId) {
            Global.setSettings(proxy(SettingsAPI.class, (m, a) -> m.equals("getColor") ? Color.WHITE : null));
            Global.setFactory(proxy(FactoryAPI.class, (m, a) -> null));
            plugin = new RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
            };
            var ships = proxy(FleetDataAPI.class, (m, a) -> switch (m) {
                case "getMembersListCopy" -> List.copyOf(living);
                case "getSnapshot" -> new ArrayList<>(snapshot);
                default -> null;
            });
            defender = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getFleetData" -> ships;
                case "getMemoryWithoutUpdate" -> defenderMemory;
                case "getFaction" -> derelicts;
                case "getId" -> "real-stock-fleet";
                case "isEmpty" -> living.isEmpty();
                default -> null;
            });
            var token = new CustomCampaignEntityAPI[1];
            var location = proxy(LocationAPI.class, (m, a) -> switch (m) {
                case "getId" -> "world-system";
                case "getAllEntities" -> List.of(token[0]);
                default -> null;
            });
            site = token[0] = proxy(CustomCampaignEntityAPI.class, (m, a) -> switch (m) {
                case "getId" -> SITE;
                case "hasTag" -> Tags.SALVAGEABLE.equals(a[0]);
                case "getCustomEntityType" -> entityType;
                case "getMemoryWithoutUpdate" -> local;
                case "getContainingLocation" -> location;
                case "getFaction" -> derelicts;
                case "isAlive" -> true;
                case "removeScriptsOfClass" -> { scriptsRemoved++; yield null; }
                default -> null;
            });
            fleetData.put("$coopExplorationDefenderId", TARGET);
            siteData.put("$hasDefenders", true);
            siteData.put("$defenderFleet", defender);
            siteData.put(MemFlags.SALVAGE_SEED, 877L);
            siteData.put(MemFlags.SALVAGE_SPECIAL_DATA, "ordinary-stock-special");
            target = site;
            dialog = proxy(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getInteractionTarget" -> target;
                case "getPlugin" -> plugin;
                default -> null;
            });
            var expression = proxy(ExpressionAPI.class, (m, a) -> null);
            var rule = proxy(RuleAPI.class, (m, a) -> switch (m) {
                case "getId" -> ruleId;
                case "getScriptCopy" -> List.of(expression);
                case "getOptions" -> List.of();
                case "runScript" -> { plugin = new FleetInteractionDialogPluginImpl(); target = defender; yield null; }
                default -> null;
            });
            var rules = proxy(RulesAPI.class, (m, a) -> m.equals("getBestMatching") ? rule : null);
            var generics = proxy(GenericPluginManagerAPI.class, (m, a) -> m.equals("pickPlugin") ? nativeCounter : null);
            var playerData = proxy(FleetDataAPI.class, (m, a) -> m.equals("getMembersListCopy") ? List.of() : null);
            var player = proxy(CampaignFleetAPI.class, (m, a) -> m.equals("getFleetData") ? playerData : null);
            var clock = proxy(CampaignClockAPI.class, (m, a) -> m.equals("getTimestamp") ? 9L : null);
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> SITE.equals(a[0]) ? site : null;
                case "getAllLocations" -> List.of(location);
                case "getRules" -> rules;
                case "getGenericPlugins" -> generics;
                case "getPlayerFleet" -> player;
                case "getClock" -> clock;
                default -> null;
            });
            Global.setSector(sector);
        }

        private FleetMemberAPI member(String id, int points) {
            return proxy(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId", "getHullId" -> id;
                case "getFleetPointCost" -> points;
                default -> null;
            });
        }

        void open() {
            var command = new CoopStockDerelictExplore();
            assertTrue(command.execute("coopStockDerelictExplore", dialog, Misc.tokenize("eligible"), scopes));
            assertTrue(command.execute("coopStockDerelictExplore", dialog, Misc.tokenize("open"), scopes));
            assertSame(defender, dialog.getInteractionTarget());
        }

        void remember(boolean openNativeRule) {
            if (openNativeRule) open();
            CoopEncounterRounds.seal(save, "round", "", "A", "H", Set.of("H", "A"), Set.of(TARGET));
            CoopEncounterRounds.confirmCasualties(save, "round", "H", TARGET, 9, Set.of("one", "two"));
            CoopEncounterRounds.confirmDefeat(save, "round", "H", TARGET, 9);
            CoopDefenderMarker.remember(sector, "round", TARGET, defender);
            CoopStockDerelictWake.remember(sector, "round", TARGET, defender, dialog);
            living.clear();
        }

        void settle() {
            CoopEncounterRounds.settleCasualtyReturn(save, "round", "H", TARGET);
            CoopEncounterRounds.settleDefeatReturn(save, "round", "H", TARGET);
        }

        float counter() { return global.getFloat(COUNTER); }

        private MemoryAPI memory(Map<String, Object> values) {
            return proxy(MemoryAPI.class, (m, a) -> switch (m) {
                case "get", "getFleet", "getLong" -> values.get(a[0]);
                case "contains" -> values.containsKey(a[0]);
                case "getBoolean" -> Boolean.TRUE.equals(values.get(a[0]));
                case "getFloat" -> ((Number) values.getOrDefault(a[0], 0)).floatValue();
                case "clear" -> { values.clear(); yield null; }
                case "unset" -> { values.remove(a[0]); yield null; }
                case "set" -> {
                    values.put((String) a[0], a[1]);
                    if (COUNTER.equals(a[0])) {
                        writes++;
                        if (interruptCounter) { interruptCounter = false; throw new IllegalStateException("counter write already occurred"); }
                    }
                    yield null;
                }
                default -> null;
            });
        }

        @Override public void close() {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }
}
