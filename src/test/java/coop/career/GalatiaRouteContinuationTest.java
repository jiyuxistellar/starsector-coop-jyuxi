package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyManager;
import com.fs.starfarer.api.impl.campaign.tutorial.CampaignTutorialScript;
import com.fs.starfarer.api.impl.campaign.tutorial.GalatianAcademyStipend;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel.TutorialMissionStage;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class GalatiaRouteContinuationTest {
    private static final String ALPHA = "galatia_jump_point_alpha";
    private static final String FRINGE = "galatia_jump_point_fringe";
    private static final String STAGE = TutorialMissionIntel.TUT_STAGE;
    private static final String CAN_STABILIZE = JumpPointInteractionDialogPluginImpl.CAN_STABILIZE;
    private static final String UNSTABLE = JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY;
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void open() {
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2_000f : 0f;
            case "getColor" -> java.awt.Color.WHITE;
            default -> null;
        }));
        CoopGuestMirrorHandle.clear();
    }

    @AfterEach void close() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        CoopGuestMirrorHandle.clear();
    }

    @Test void bothOriginalJumpPointsAndBothPersonalReportsSurviveARebuildOfTheRoomAndGuests() throws Exception {
        var host = new Seat("H", 10f, 90);
        var first = new Seat("A", 6f, 120);
        var second = new Seat("B", 13f, 230);
        host.use();
        CoopGuestMirrorHandle.publish("A", host.world.fleet(1000));
        CoopGuestMirrorHandle.publish("B", host.world.fleet(2000));
        var journal = new CareerTransfers(host.world.save, "H");
        var openRoute = new SharedGalatiaTutorial(host.world.sector, "H", journal);

        choose(openRoute, "A", "ALPHA");
        assertEquals(1f, host.world.gates.get(ALPHA).getExpire(UNSTABLE));
        assertEquals(0f, host.world.gates.get(FRINGE).getExpire(UNSTABLE));
        host.world.mission.advance(1);
        assertEquals("STABILIZED", host.world.flags.get(STAGE));
        choose(openRoute, "B", "FRINGE");
        assertEquals(1f, host.world.gates.get(FRINGE).getExpire(UNSTABLE));

        CoopGuestMirrorHandle.clear();
        host.world.paused = true;
        CoopGuestMirrorHandle.publish("A", host.world.fleet(0));
        CoopGuestMirrorHandle.publish("B", host.world.fleet(2000));
        journal = new CareerTransfers(host.world.save, "H");
        openRoute = new SharedGalatiaTutorial(host.world.sector, "H", journal);
        choose(openRoute, "A", "OPEN_ROUTE");
        assertEquals("DELIVER_REPORT", host.world.flags.get(STAGE));
        assertFalse(host.world.cutOff);
        assertEquals(0, host.stipends());
        assertEquals(2, host.world.admittedMarkets.size());
        assertEquals(2, journal.pending("A").size());
        assertTrue(journal.pending("B").isEmpty());
        assertFalse(host.world.gates.get(ALPHA).getBoolean(UNSTABLE));
        assertFalse(host.world.gates.get(FRINGE).getBoolean(UNSTABLE));
        assertNull(openRoute.card("A"));
        openRoute.advance();
        assertEquals(2, journal.pending("A").size());

        Map<String, Object> route = openRoute.snapshot();
        first.apply(route);
        second.apply(route);
        assertFalse(first.world.cutOff);
        assertFalse(second.world.cutOff);
        assertTrue(first.world.flags.getBoolean("$playerReceivingGAStipend"));
        assertFalse(second.world.flags.getBoolean("$playerReceivingGAStipend"));
        assertEquals(1, first.stipends());
        assertEquals(0, second.stipends());
        first.apply(route);
        assertEquals(1, first.stipends());
        assertEquals(50, first.fuelEstimate());
        assertEquals(110, second.fuelEstimate());
        assertEquals(120f, first.cargo.getFuel());
        assertEquals(230f, second.cargo.getFuel());

        first.use();
        var payments = new CareerTransfers(first.world.save, "A");
        for (var payment : journal.pending("A")) {
            assertEquals("APPLIED", payments.apply("A", payment, first.fleet));
            assertEquals("APPLIED", payments.apply("A", payment, first.fleet));
        }
        assertEquals(11_500f, first.wallet.get());
        assertEquals(1_500f, second.wallet.get());
        assertEquals(.10f, first.world.standings.get(first.world.mission.getMainContact().getId()));
        assertFalse(first.world.standings.containsKey(host.world.mission.getMainContact().getId()));
        assertTrue(second.world.standings.isEmpty());

        // Crossing hyperspace is an offline location/stock-fuel input. The original report remains personal.
        first.leaveThrough(ALPHA, 14);
        second.leaveThrough(FRINGE, 33);
        Map<String, String> reportA = first.capture();
        Map<String, String> reportB = second.capture();
        assertEquals("PENDING", reportA.get("stage"));
        assertEquals("PENDING", reportB.get("stage"));
        assertNotEquals(reportA.get("contact"), reportB.get("contact"));
        var reconnection = new Seat("A", 6f, (int) first.cargo.getFuel());
        reconnection.use();
        reconnection.world.paused = true;
        assertThrows(IllegalArgumentException.class, () -> CoopGalatiaReport.restore(reconnection.world.sector, reportB, "A", false));
        CoopGalatiaReport.restore(reconnection.world.sector, reportA, "A", false);
        reconnection.leaveThroughForRestoredReport();
        assertTrue(reconnection.report(true));
        assertEquals("DONE", reconnection.capture().get("stage"));
        assertFalse(reconnection.report(true));
        assertEquals(106f, reconnection.cargo.getFuel());

        assertTrue(second.report(true));
        assertEquals("DONE", second.capture().get("stage"));
        assertEquals(.05f, second.world.standings.get(Factions.HEGEMONY));
        assertEquals(.10f, second.world.standings.get(second.world.jangalaCommander.getId()));
        assertEquals(197f, second.cargo.getFuel());

        var wireA = reconnection.completion();
        var wireB = second.completion();
        host.use();
        host.bounties.clear();
        CoopGalatiaReport.receive(host.world.sector, "B", wireA, host.bounties::add);
        assertTrue(host.bounties.isEmpty());
        CoopGalatiaReport.receive(host.world.sector, "A", wireA, host.bounties::add);
        CoopGalatiaReport.receive(host.world.sector, "A", wireA, host.bounties::add);
        CoopGalatiaReport.receive(host.world.sector, "B", wireB, host.bounties::add);
        assertEquals(List.of(host.world.jangalaMarket, host.world.jangalaMarket), host.bounties);
    }

    private static void choose(SharedGalatiaTutorial route, String actor, String code) {
        var card = route.card(actor);
        assertTrue(card.choices().stream().anyMatch(choice -> code.equals(choice.id())), () -> code + ": " + card);
        assertEquals("已提交本人完成的教程步骤", route.execute(actor, card, code));
    }

    private static final class Seat {
        final String actor;
        final SharedGalatiaTutorialTest.World world;
        final MutableValue wallet = new MutableValue(1500f);
        final List<MarketAPI> bounties = new ArrayList<>();
        final CargoAPI cargo;
        final CampaignFleetAPI fleet;
        private float fuel;
        private StarSystemAPI current;

        Seat(String actor, float fuelPerLightYear, int initialFuel) throws Exception {
            this.actor = actor;
            world = new SharedGalatiaTutorialTest.World();
            world.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, actor);
            world.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "galatia-room");
            world.phase(TutorialMissionStage.GO_STABILIZE);
            world.flags.set(STAGE, "GO_STABILIZE");
            world.flags.set(CampaignTutorialScript.USE_TUTORIAL_RESPAWN, true);
            world.gates.values().forEach(gate -> gate.set(CAN_STABILIZE, true));
            current = world.system;
            fuel = initialFuel;
            cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> wallet;
                case "getFuel" -> fuel;
                default -> null;
            });
            var logistics = proxy(FleetLogisticsAPI.class,
                    (name, args) -> "getFuelCostPerLightYear".equals(name) ? fuelPerLightYear : null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getLogistics" -> logistics;
                case "getContainingLocation" -> current;
                case "getLocationInHyperspace", "getLocation" -> new Vector2f();
                default -> null;
            });
            world.localFleet = fleet;
            new SystemBountyManager() {
                @Override public boolean isActive(MarketAPI market) { return true; }
                @Override public void addOrResetBounty(MarketAPI market) { bounties.add(market); }
            };
        }

        void use() { Global.setSector(world.sector); }
        void apply(Map<String, Object> snapshot) {
            use();
            new SharedGalatiaTutorial(world.sector, "H", new CareerTransfers(world.save, actor)).apply(actor, snapshot);
        }
        int stipends() {
            return (int) world.listeners.stream().filter(GalatianAcademyStipend.class::isInstance).count();
        }
        int fuelEstimate() { return (int) world.mission.getMainContact().getMemoryWithoutUpdate().get("$jangalaFuel"); }
        void leaveThrough(String gate, int usedFuel) {
            assertFalse(world.gates.get(gate).getBoolean(UNSTABLE));
            fuel -= usedFuel;
            current = world.corvus;
        }
        void leaveThroughForRestoredReport() { current = world.corvus; }
        Map<String, String> capture() { use(); return CoopGalatiaReport.capture(world.sector); }
        Map<String, Object> completion() {
            use();
            var wire = new HashMap<String, Object>();
            CoopGalatiaReport.write(world.sector, wire);
            return wire;
        }
        boolean report(boolean confirm) {
            use();
            assertSame(world.corvus, fleet.getContainingLocation());
            PersonAPI who = world.jangalaCommander;
            var options = proxy(OptionPanelAPI.class, (name, args) -> null);
            var text = proxy(com.fs.starfarer.api.campaign.TextPanelAPI.class, (name, args) -> null);
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> world.jangala;
                case "getOptionPanel" -> options;
                case "getTextPanel" -> text;
                default -> null;
            });
            return CoopGalatiaReport.rule(dialog, Map.of(MemKeys.LOCAL, who.getMemoryWithoutUpdate()), confirm, bounties::add);
        }
    }
}
