package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlanetSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.characters.MarketConditionSpecAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.SurveyPluginImpl;
import com.fs.starfarer.api.impl.campaign.abilities.RemoteSurveyAbility;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.intel.misc.RemoteSurveyDataForPlanetIntel;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativePlanetSurveyTest {
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();
    private long now = 1_000_000L;

    @BeforeEach void settings() {
        var spec = proxy(AbilitySpecAPI.class, (method, args) -> null);
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getAbilitySpec" -> spec;
            case "getNewPluginInstance" -> new SurveyPluginImpl();
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void twoSeatsSurveySamePlanetWhileReorderedReportsAndColdRejoinKeepResultsAndCargoSeparate() {
        var host = new Seat(null, () -> now);
        var explorer = new Seat("walking-owner", () -> now);
        var probe = new Seat("probe-owner", () -> now);
        for (var seat : List.of(host, explorer, probe)) seat.poll();

        Global.setSector(explorer.sector);
        var survey = new SurveyPluginImpl();
        survey.init(explorer.fleet, explorer.planet);
        int consumed = survey.getConsumed().get(Commodities.SUPPLIES);
        assertTrue(consumed > 0);
        survey.getConsumed().forEach((item, amount) -> explorer.fleet.getCargo().removeCommodity(item, amount));
        Misc.setFullySurveyed(explorer.market, null, false);
        String data = survey.getSurveyDataType(explorer.planet);
        assertNotNull(data);
        Misc.addSurveyDataFor(explorer.planet, null);

        Global.setSector(probe.sector);
        var nativeProbe = new RemoteProbe();
        nativeProbe.init(Abilities.REMOTE_SURVEY, probe.fleet);
        assertSame(probe.planet, nativeProbe.findBestPlanet());
        nativeProbe.perform();
        assertNull(nativeProbe.findBestPlanet());
        assertEquals(MarketAPI.SurveyLevel.PRELIMINARY, probe.level);
        assertTrue(probe.intel.get(0) instanceof RemoteSurveyDataForPlanetIntel);
        assertFalse(probe.conditionSeen);
        assertEquals(50f, probe.cargo.get(Commodities.SUPPLIES));
        assertFalse(probe.cargo.containsKey(data));
        assertEquals(50f - consumed, explorer.cargo.get(Commodities.SUPPLIES));
        assertEquals(1f, explorer.cargo.get(data));

        now += CoopCampaignReplicator.SKELETON_POLL_INTERVAL_MILLIS;
        explorer.poll();
        probe.poll();
        var preliminary = probe.singleSurvey();
        var complete = explorer.singleSurvey();
        assertEquals("probe-owner", CoopMessages.requiredPayloadString(preliminary, "actingPlayerId"));
        assertEquals("walking-owner", CoopMessages.requiredPayloadString(complete, "actingPlayerId"));
        host.receive(preliminary);
        assertEquals(MarketAPI.SurveyLevel.PRELIMINARY, host.level);
        host.receive(complete);
        host.receive(preliminary);
        assertEquals(MarketAPI.SurveyLevel.FULL, host.level);
        assertTrue(host.conditionSeen);
        assertFalse(host.cargo.containsKey(data));
        probe.receive(complete);
        assertTrue(probe.conditionSeen);
        assertFalse(probe.cargo.containsKey(data));
        assertEquals(50f, probe.cargo.get(Commodities.SUPPLIES));

        var oldSave = new Seat("returning-guest", () -> now);
        oldSave.level = MarketAPI.SurveyLevel.SEEN;
        host.net.sent.clear();
        host.sync.rearmSessionBaselines();
        host.poll();
        var restored = host.singleSurvey();
        oldSave.receive(restored);
        assertEquals(MarketAPI.SurveyLevel.FULL, oldSave.level);
        assertTrue(oldSave.conditionSeen);
        assertEquals(50f, oldSave.cargo.get(Commodities.SUPPLIES));
        assertFalse(oldSave.cargo.containsKey(data));
    }

    private static CoopSessionState guest(String player) {
        var state = new CoopSessionState(() -> player);
        state.startGuest(player);
        state.guestAcceptLobby("lobby-a", new CoopPlayerInfo("host-player", "Host"));
        state.guestAcceptHandshake("session-a");
        state.recordSeedLock(123L, "seed-a", "fingerprint-a");
        return state;
    }

    private static final class RemoteProbe extends RemoteSurveyAbility {
        void perform() { applyEffect(1f, 1f); }
    }

    private static final class Seat {
        final Map<String, Float> cargo = new HashMap<>(Map.of(Commodities.SUPPLIES, 50f));
        final CampaignFleetAPI fleet;
        final PlanetAPI planet;
        final MarketAPI market;
        final SectorAPI sector;
        final RecordingNetService net;
        final CoopCampaignReplicator sync;
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<PlanetAPI> bodies = new ArrayList<>();
        MarketAPI.SurveyLevel level = MarketAPI.SurveyLevel.NONE;
        boolean conditionSeen;

        Seat(String actor, LongSupplier time) {
            var systemMemory = memory(new HashMap<>());
            var system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getId" -> "survey-region";
                case "getPlanets" -> bodies;
                case "getEntitiesWithTag" -> List.of();
                case "getMemoryWithoutUpdate" -> systemMemory;
                default -> null;
            });
            var conditionSpec = proxy(MarketConditionSpecAPI.class, (method, args) -> null);
            var conditions = proxy(MarketConditionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "unremarkable";
                case "getSpec" -> conditionSpec;
                case "setSurveyed" -> { conditionSeen = (Boolean) args[0]; yield null; }
                default -> null;
            });
            market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "survey-market";
                case "getSurveyLevel" -> level;
                case "setSurveyLevel" -> { level = (MarketAPI.SurveyLevel) args[0]; yield null; }
                case "getHazardValue" -> 1f;
                case "hasCondition" -> Conditions.HABITABLE.equals(args[0]);
                case "getConditions" -> List.of(conditions);
                default -> null;
            });
            var planetMemory = memory(new HashMap<>());
            var planetSpec = proxy(PlanetSpecAPI.class, (method, args) -> null);
            planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "same-survey-world";
                case "getMarket" -> market;
                case "getSpec" -> planetSpec;
                case "getRadius" -> 70f;
                case "getStarSystem", "getContainingLocation" -> system;
                case "getMemoryWithoutUpdate" -> planetMemory;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            bodies.add(planet);
            var dynamic = proxy(DynamicStatsAPI.class, (method, args) -> "getStat".equals(method) ? new MutableStat(1f) : null);
            var stats = proxy(MutableFleetStatsAPI.class, (method, args) -> switch (method) {
                case "getDynamic" -> dynamic;
                case "getFleetwideMaxBurnMod", "getDetectedRangeMod" -> new StatBonus();
                case "getAccelerationMult" -> new MutableStat(1f);
                default -> null;
            });
            var inventory = proxy(CargoAPI.class, (method, args) -> {
                if ("addCommodity".equals(method) || "removeCommodity".equals(method)) {
                    float amount = ((Number) args[1]).floatValue();
                    cargo.merge((String) args[0], "addCommodity".equals(method) ? amount : -amount, Float::sum);
                }
                return null;
            });
            var data = proxy(FleetDataAPI.class, (method, args) -> "getMembersListCopy".equals(method) ? List.of() : null);
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> inventory;
                case "getFleetData" -> data;
                case "getStarSystem", "getContainingLocation" -> system;
                case "getStats" -> stats;
                default -> null;
            });
            var intelManager = proxy(IntelManagerAPI.class, (method, args) -> {
                if ("addIntel".equals(method)) intel.add((IntelInfoPlugin) args[0]);
                if ("getIntel".equals(method)) return List.copyOf(intel);
                return null;
            });
            var sectorMemory = memory(new HashMap<>());
            var dataStore = new HashMap<String, Object>();
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getAllLocations" -> List.of(system);
                case "getPlayerFleet" -> fleet;
                case "getCurrentLocation" -> system;
                case "getIntelManager" -> intelManager;
                case "getMemoryWithoutUpdate" -> sectorMemory;
                case "getPersistentData" -> dataStore;
                case "getEntityById" -> "same-survey-world".equals(args[0]) ? planet : null;
                default -> null;
            });
            net = new RecordingNetService(actor == null ? CoopConnectionRole.HOST : CoopConnectionRole.GUEST);
            sync = new CoopCampaignReplicator(net, actor == null ? activeHostSession() : guest(actor), time);
        }

        void poll() {
            Global.setSector(sector);
            sync.tickWorldDeltas();
        }

        void receive(CoopMessages.Message message) {
            Global.setSector(sector);
            sync.handle(message);
        }

        CoopMessages.Message singleSurvey() {
            var reports = net.sent.stream().filter(m -> m.type() == CoopMessages.Type.WORLD_DELTA
                    && "SURVEY".equals(CoopMessages.requiredPayloadString(m, "kind"))).toList();
            assertEquals(1, reports.size());
            return reports.get(0);
        }
    }
}
