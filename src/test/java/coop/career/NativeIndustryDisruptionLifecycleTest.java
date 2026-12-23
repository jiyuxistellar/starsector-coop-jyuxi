package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.graid.DisruptIndustryRaidObjectivePluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry;
import com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry.Stage;
import com.fs.starfarer.api.impl.campaign.missions.DisruptHeavyIndustry;
import com.fs.starfarer.api.impl.campaign.missions.DisruptSpaceport;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.colony.CoopRaidOutcomeSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeIndustryDisruptionLifecycleTest {
    @ParameterizedTest
    @ValueSource(strings = {"dhi", "dsp"})
    void onlyTheDisruptedTargetFromTheCurrentActionPaysEvenWhenTheDialogStaysOpen(String missionId) throws Exception {
        try (var world = new World(missionId)) {
            assertTrue(world.assignment.assign("job", world.mission, "A"));
            var visit = new MarketCMD.TempData();
            world.target.days.set(90);
            var unassigned = world.objective(world.target, 0);
            var wrong = world.objective(world.alternative, 5);
            visit.objectives.addAll(List.of(unassigned, wrong));
            world.execute(wrong);
            world.capture.reportRaidToDisruptFinished(null, world.market, visit, world.target.api);
            world.capture.reportRaidToDisruptFinished(null, world.market, visit, world.alternative.api);
            assertEquals(1, world.outcomes.size());
            var wrongReceipt = world.outcomes.get(0);
            assertEquals(List.of(world.alternative.id), wrongReceipt.industries().stream()
                    .map(CoopRaidOutcomeSync.IndustryState::industryId).toList());
            assertEquals(90f, world.target.days.get());
            world.observe("A", wrongReceipt);
            assertEquals(Stage.DISRUPT, world.mission.getCurrentStage());
            assertTrue(world.book.pending("A").isEmpty());

            world.target.days.set(0);
            var actual = world.objective(world.target, 8);
            visit.objectives = new ArrayList<>(List.of(actual));
            float wrongDays = world.alternative.days.get();
            world.execute(actual);
            float remainingDays = world.target.days.get();
            assertTrue(remainingDays >= 30f);
            assertEquals(wrongDays, world.alternative.days.get());
            world.capture.reportRaidToDisruptFinished(null, world.market, visit, world.target.api);
            assertEquals(2, world.outcomes.size());
            var rightReceipt = world.outcomes.get(1);
            assertEquals(remainingDays, rightReceipt.industries().get(0).disruptedDays());
            world.observe("B", rightReceipt);
            assertEquals(Stage.DISRUPT, world.mission.getCurrentStage());
            world.observe("A", rightReceipt);
            assertEquals(Stage.COMPLETED, world.mission.getCurrentStage());
            assertTrue(world.marketFlags.getBoolean("$" + missionId + "_raidedTargetIndustry"));
            assertTrue(world.mission.getResult().success);
            assertEquals(0, world.mission.getResult().reward);
            world.reopen();
            world.observe("A", rightReceipt);
            world.assignment.reconcile(world.missions, world.owners);
            var effect = world.book.pending("A").stream().filter(row -> row.kind().equals("CREDITS")).findFirst().orElseThrow();
            assertEquals(48000, effect.quantity());
            var guestBook = new CareerTransfers(new HashMap<>(), "A");
            assertEquals("REFUSED", guestBook.apply("B", effect, world.walletFleet));
            assertEquals("APPLIED", guestBook.apply("A", effect, world.walletFleet));
            assertEquals("APPLIED", guestBook.apply("A", effect, world.walletFleet));
            assertEquals(48000f, world.received.get());
            assertTrue(world.book.pending("B").isEmpty());
            assertTrue(world.book.pending("host").isEmpty());
            assertEquals(remainingDays, world.target.days.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"dhi", "dsp"})
    void aNewRaidReceiptCannotClaimAnExpiredIndustryContract(String missionId) throws Exception {
        try (var world = new World(missionId)) {
            assertTrue(world.assignment.assign("job", world.mission, "A"));
            NativeContactProductionLifecycleTest.field(BaseHubMission.class, world.mission, "elapsed", 61f);
            var visit = new MarketCMD.TempData();
            var actual = world.objective(world.target, 8);
            visit.objectives.add(actual);
            world.execute(actual);
            world.capture.reportRaidToDisruptFinished(null, world.market, visit, world.target.api);
            world.observe("A", world.outcomes.get(0));
            world.reopen();
            world.assignment.reconcile(world.missions, world.owners);
            assertEquals(Stage.DISRUPT, world.mission.getCurrentStage());
            assertFalse(world.marketFlags.getBoolean("$" + missionId + "_raidedTargetIndustry"));
            assertTrue(world.book.pending("A").isEmpty());
        }
    }

    private static final class Facility {
        final String id;
        final MutableValue days = new MutableValue(0);
        final Industry api;

        Facility(String id) {
            this.id = id;
            var spec = proxy(IndustrySpecAPI.class, (name, args) -> name.equals("getDisruptDanger") ? MarketCMD.RaidDangerLevel.HIGH : null);
            api = proxy(Industry.class, (name, args) -> switch (name) {
                case "getId", "getCurrentName" -> id;
                case "getDisruptedDays" -> days.get();
                case "getSpec" -> spec;
                case "setDisrupted" -> { days.set(((Number) args[0]).floatValue()); yield null; }
                default -> null;
            });
        }
    }

    private static final class World implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final FactoryAPI previousFactory = Global.getFactory();
        final MarketAPI market;
        final SectorAPI sector;
        final BaseDisruptIndustry mission;
        final Facility target;
        final Facility alternative;
        final Map<String, String> owners = Map.of("job", "A");
        final Map<String, IntelInfoPlugin> missions;
        final List<CoopRaidOutcomeSync.Outcome> outcomes = new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI marketFlags = memory(new HashMap<>());
        final MutableValue received = new MutableValue(0);
        final CampaignFleetAPI walletFleet = wallet(received);
        final CoopRaidOutcomeSync.HostileActCapture capture = new CoopRaidOutcomeSync.HostileActCapture(new CoopRaidOutcomeSync.Sink() {
            @Override public boolean shouldCaptureRaidOutcome() { return true; }
            @Override public String raidActingPlayerId() { return "A"; }
            @Override public void onRaidOutcomeCaptured(CoopRaidOutcomeSync.Outcome outcome) {
                outcomes.add(CoopRaidOutcomeSync.decode(outcome.encode()));
            }
        });
        Map<String, Object> save = new HashMap<>();
        CareerTransfers book;
        NativeRaidAssignments assignment;

        World(String missionId) throws Exception {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            boolean airfield = "dsp".equals(missionId);
            mission = airfield ? new DisruptSpaceport() : new DisruptHeavyIndustry();
            target = new Facility(airfield ? "spaceport" : "heavyindustry");
            alternative = new Facility(airfield ? "megaport" : "orbitalworks");
            var enemy = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? "pirates" : null);
            var issuer = proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> "independent";
                case "isHostileTo" -> !airfield;
                default -> null;
            });
            market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "target-market";
                case "getFaction" -> enemy;
                case "getFactionId" -> enemy.getId();
                case "isInEconomy" -> true;
                case "getSize" -> 4;
                case "getMemory", "getMemoryWithoutUpdate" -> marketFlags;
                case "getIndustry" -> target.id.equals(args[0]) ? target.api : alternative.id.equals(args[0]) ? alternative.api : null;
                default -> null;
            });
            var person = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> "issuer";
                case "getName" -> new FullName("Native", "Issuer", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                case "getMarket" -> market;
                case "getFaction" -> issuer;
                default -> null;
            });
            var engine = CareerEngineFixture.sector(save, new ArrayList<>(List.of(mission)));
            var economy = proxy(EconomyAPI.class, (name, args) -> name.equals("getMarket") && market.getId().equals(args[0]) ? market : null);
            var hostWallet = wallet(new MutableValue(0));
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> hostWallet;
                case "getEconomy" -> economy;
                case "getIntelManager" -> engine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                case "getPersistentData" -> save;
                case "getMemory", "getMemoryWithoutUpdate" -> engine.getMemoryWithoutUpdate();
                default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId(missionId);
            mission.setPersonOverride(person);
            mission.setSuccessStage(Stage.COMPLETED);
            mission.addNoPenaltyFailureStages(Stage.FAILED_NO_PENALTY);
            mission.setFailureStage(Stage.FAILED);
            mission.setTimeLimit(Stage.FAILED, 60f, null);
            mission.setCreditReward(48000);
            mission.setXPReward(800);
            FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.DISRUPT);
            NativeContactProductionLifecycleTest.field(BaseDisruptIndustry.class, mission, "market", market);
            NativeContactProductionLifecycleTest.field(BaseDisruptIndustry.class, mission, "industry", target.api);
            NativeContactProductionLifecycleTest.field(BaseDisruptIndustry.class, mission, "disruptDays", 30);
            missions = Map.of("job", mission);
            reopen();
        }

        DisruptIndustryRaidObjectivePluginImpl objective(Facility facility, int marines) {
            var objective = new DisruptIndustryRaidObjectivePluginImpl(market, facility.api);
            objective.setMarinesAssigned(marines);
            return objective;
        }

        void execute(DisruptIndustryRaidObjectivePluginImpl objective) {
            var text = proxy(TextPanelAPI.class, (name, args) -> null);
            assertTrue(objective.performRaid(null, new Random(23), 1f, text) > 0);
        }

        void observe(String player, CoopRaidOutcomeSync.Outcome outcome) {
            assignment.raid(player, market, outcome, missions, owners);
        }

        void reopen() {
            save = new HashMap<>(save);
            save.replaceAll((key, value) -> value instanceof Map<?, ?> map ? new HashMap<>(map) : value);
            book = new CareerTransfers(save, "host");
            assignment = new NativeRaidAssignments(sector, book);
        }

        private static CampaignFleetAPI wallet(MutableValue credits) {
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? credits : null);
            return proxy(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? cargo : null);
        }

        @Override public void close() {
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }
}
