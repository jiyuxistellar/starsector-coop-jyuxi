package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.ImportanceData;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.rewards.NativeMissionRewardFixture;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopResearchDeliveryReceiptTest {
    private final Map<String, Object> save = new HashMap<>();
    private final ArrayList<IntelInfoPlugin> visible = new ArrayList<>();
    private FactoryAPI previousFactory;
    private SectorAPI previousSector;
    private SectorAPI sector;

    @BeforeEach
    void setUp() {
        previousSector = Global.getSector();
        previousFactory = Global.getFactory();
        Global.setFactory(CareerEngineFixture.factory());
        sector = CareerEngineFixture.sector(save, visible);
        Global.setSector(sector);
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
    }

    @AfterEach
    void restore() {
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
    }

    @Test
    void reloadReconcilesOnlyTheEscrowExecutorsOriginalPassengerWithoutReplayingIt() {
        var original = new Vip();
        register("vip", original);
        var custody = new ResearchCustody(save);
        custody.observe("vip", "DELIVER_VIP", true, true, "A");
        var offline = custody.presence("vip", false, 1);
        assertTrue(custody.take("vip", offline.version(), "B", 6, 5));
        offline = new ResearchCustody(save).presence("vip", false, 9);
        assertTrue(custody.take("vip", offline.version(), "C", 14, 5));
        assertFalse(custody.beginDelivery("vip", "A"));
        assertFalse(custody.beginDelivery("vip", "B"));
        assertTrue(custody.beginDelivery("vip", "C"));
        long submission = custody.get("vip").version();

        var retired = new HashMap<>(save);
        retired.put(ResearchCustody.KEY, new LinkedHashMap<>(CareerBoard.table(save, "research")));
        retired.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("vip", original)));
        sector = CareerEngineFixture.sector(retired, visible);
        Global.setSector(sector);
        var restored = new ResearchCustody(retired);
        restored.rejectDelivery("vip", "A");
        assertFalse(restored.beginDelivery("vip", "C"));

        var replacement = new Vip();
        replacement.completed(true);
        visible.add(replacement);
        sector.getMemoryWithoutUpdate().set(CoopAcademyVipDelivery.REFERENCE, replacement);
        original.completed(false);
        var controller = controller(retired);
        controller.scan();
        assertTrue(restored.deliveryPending("vip"));
        assertEquals(submission, restored.get("vip").version());
        assertEquals("vip", NativeCareerMissions.savedIdentity(sector, original));

        original.completed(true);
        controller.scan();
        var receipt = restored.get("vip");
        assertEquals("DELIVERED", receipt.state());
        assertEquals("A", receipt.holder());
        assertEquals("C", receipt.executor());
        assertEquals(submission + 1, receipt.version());
        assertFalse(receipt.deliveryPending());
        for (String player : new String[]{"A", "B", "C", "H"}) {
            assertFalse(restored.beginDelivery("vip", player));
        }
        controller.scan();
        assertEquals(receipt, restored.get("vip"));
    }

    @Test
    void stockArtifactProofSurvivesGlobalFlagCleanupAndPendingBlocksNativeGreeting() {
        var artifact = new Artifact();
        register("artifact", artifact);
        var memory = sector.getMemoryWithoutUpdate();
        memory.set("$gaDA_ref", artifact);
        var custody = new ResearchCustody(save);
        custody.observe("artifact", "RETURN_TO_ACADEMY", true, true, "H");
        assertFalse(CoopAcademyArtifactReturn.blocksLocalGreeting(sector));
        assertTrue(custody.beginDelivery("artifact", "H"));
        assertTrue(CoopAcademyArtifactReturn.blocksLocalGreeting(sector));
        custody.rejectDelivery("artifact", "H");
        assertFalse(CoopAcademyArtifactReturn.blocksLocalGreeting(sector));

        artifact.completed();
        memory.unset("$gaDA_ref");
        memory.unset("$gaDA_returnedWidget");
        controller(save).scan();
        assertEquals("DELIVERED", custody.get("artifact").state());
        assertEquals("H", custody.get("artifact").executor());
    }

    @Test
    void twiceAbsentExecutorsCanBeReplacedBeforeOneAuthorizedOriginalHandIn() {
        var artifact = new Artifact();
        register("artifact", artifact);
        var custody = new ResearchCustody(save);
        custody.observe("artifact", "RETURN_TO_ACADEMY", true, true, "A");
        var first = custody.presence("artifact", false, 5);
        assertFalse(custody.take("artifact", first.version(), "B", 9, 5));
        assertTrue(custody.take("artifact", first.version(), "B", 10, 5));
        assertFalse(custody.take("artifact", first.version(), "C", 10, 5));

        var reopenedSave = new HashMap<>(save);
        reopenedSave.put(ResearchCustody.KEY, new LinkedHashMap<>(CareerBoard.table(save, "research")));
        sector = CareerEngineFixture.sector(reopenedSave, visible);
        Global.setSector(sector);
        var reopened = new ResearchCustody(reopenedSave);
        var second = reopened.presence("artifact", false, 20);
        assertTrue(reopened.take("artifact", second.version(), "C", 25, 5));
        assertEquals("C", reopened.get("artifact").executor());
        assertFalse(reopened.beginDelivery("artifact", "A"));
        assertFalse(reopened.beginDelivery("artifact", "B"));
        assertTrue(reopened.beginDelivery("artifact", "C"));
        var pending = reopened.presence("artifact", false, 100);
        assertFalse(reopened.take("artifact", pending.version(), "A", 200, 5));

        artifact.completed();
        controller(reopenedSave).scan();
        assertEquals("DELIVERED", reopened.get("artifact").state());
        assertFalse(reopened.beginDelivery("artifact", "C"));
    }

    @Test
    void artifactTurnInSharesStockCreditsAndExperienceWhileOnlyTheDelivererEarnsStanding() throws Exception {
        var world = new CoopAcademyVipDeliveryTest.DeliveryWorld();
        SettingsAPI priorSettings = Global.getSettings();
        Global.setSector(world.sector);
        Global.setSettings(CoopAcademyVipDeliveryTest.DeliveryWorld.settings());
        try {
            var issuer = world.person(People.SEBESTYEN, "independent", world.port);
            var mission = new GADerelictArtifact();
            var delivery = GADerelictArtifact.Stage.RETURN_TO_ACADEMY;
            mission.setMissionId("gaDA");
            mission.setPersonOverride(issuer);
            mission.setCreditReward(8000);
            mission.setXPReward(1200);
            mission.setDefaultGARepRewards();
            mission.setSuccessStage(GADerelictArtifact.Stage.COMPLETED);
            mission.connectWithGlobalFlag(delivery, GADerelictArtifact.Stage.COMPLETED, "$gaDA_returnedWidget");
            FourPlayerFieldReviewTest.field(mission, "currentStage", delivery);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "entity", world.geography.array);
            mark(mission, delivery, issuer, "$gaDA_returnHere");
            world.flags.set("$gaDA_ref", mission);
            world.flags.set("$gaDA_gotWidget", true);
            String id = "original-artifact";
            world.saved.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of(id, mission)));
            CareerBoard.table(world.saved, "owners").put(id, "A");
            world.intel.add(mission);
            var custody = new ResearchCustody(world.saved);
            custody.observe(id, delivery.name(), true, true, "A");
            var initial = new LinkedHashMap<String, Float>();
            for (var seat : List.of("H", "A", "B", "C")) {
                float rank = initial.size() / 20f;
                initial.put(seat + "|" + People.SEBESTYEN, rank);
                initial.put(seat + "|independent", rank / 2);
            }
            world.standing.putAll(initial);

            try (var rewards = new NativeMissionRewardFixture(actor -> world.local = actor)) {
                rewards.tick();
                var ledger = new CareerTransfers(world.saved, "H");
                var authority = world.authority(ledger);
                authority.scan();
                String offer = AcademyArtifactHandoff.option("B");
                assertTrue(authority.execute("A", world.card(authority, "A", id, offer), offer).contains("已请求"));
                var afterOffer = world.authority(new CareerTransfers(world.saved, "H"));
                afterOffer.scan();
                assertTrue(afterOffer.execute("B", world.card(afterOffer, "B", id, AcademyArtifactHandoff.ACCEPT),
                        AcademyArtifactHandoff.ACCEPT).contains("已接收"));
                afterOffer.scan();
                assertEquals("B", custody.get(id).holder());
                assertEquals("B", custody.get(id).executor());
                String returnWidget = "RETURN_WIDGET";
                var offerReturn = world.card(afterOffer, "B", id, returnWidget);
                for (var other : List.of("H", "A", "C")) afterOffer.execute(other, offerReturn, returnWidget);
                assertEquals(delivery, mission.getCurrentStage());
                world.interruptedFlag = "$gaDA_returnedWidget";
                assertThrows(IllegalStateException.class, () -> afterOffer.execute("B", offerReturn, returnWidget));
                assertTrue(custody.deliveryPending(id));
                var reloaded = world.authority(new CareerTransfers(world.saved, "H"));
                reloaded.scan();
                reloaded.scan();
                assertEquals("DELIVERED", custody.get(id).state());
                assertEquals(GADerelictArtifact.Stage.COMPLETED, mission.getCurrentStage());
                assertTrue(mission.getResult().success);
                assertEquals(8000f, world.balances.get("H").get());
                assertEquals(1200L, world.experience.get("H"));
                assertEquals(initial, world.standing);
                var rep = ledger.pending("B");
                assertEquals(2, rep.size());
                for (var effect : rep) {
                    assertEquals(PersonalStoryStanding.KIND, effect.kind());
                    for (var other : List.of("H", "A", "C"))
                        assertEquals("REFUSED", new CareerTransfers(new HashMap<>(), other).apply(other, effect, world.fleets.get(other)));
                    settle(world, world.clientSaves.computeIfAbsent("B", seat -> new HashMap<>()), ledger, effect);
                }
                initial.compute("B|" + People.SEBESTYEN, (key, value) -> value + RepRewards.VERY_HIGH);
                initial.compute("B|independent", (key, value) -> value + RepRewards.MEDIUM);
                assertEquals(initial, world.standing);
                rewards.reconnect("B");
                for (int cycle = 0; cycle < 5; cycle++) rewards.tick();
                for (var seat : List.of("H", "A", "B", "C")) {
                    assertEquals(8000f, world.balances.get(seat).get());
                    assertEquals(1200L, world.experience.get(seat));
                    assertTrue(ledger.pending(seat).isEmpty());
                }
                assertEquals(initial, world.standing);
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSettings(priorSettings);
            Global.setSector(sector);
        }
    }

    @Test
    void ransomTurnInInterruptedBeforeTheStockFlagStillContinuesForTheSecondCustodian() throws Exception {
        var mission = new GARansomResearcher();
        mission.setMissionId("gaRR");
        mission.setSuccessStage(GARansomResearcher.Stage.COMPLETED);
        FourPlayerFieldReviewTest.field(mission, "currentStage", GARansomResearcher.Stage.RETURN_TO_ACADEMY);
        mission.connectWithGlobalFlag(GARansomResearcher.Stage.RETURN_TO_ACADEMY,
                GARansomResearcher.Stage.COMPLETED, "$gaRR_completed");
        register("ransom", mission);
        var custody = new ResearchCustody(save);
        custody.confirmAcquisition("ransom", "RETURN_TO_ACADEMY", "A");
        var absent = custody.presence("ransom", false, 1);
        assertTrue(custody.take("ransom", absent.version(), "B", 6, 5));
        absent = custody.presence("ransom", false, 10);
        assertTrue(custody.take("ransom", absent.version(), "C", 15, 5));
        for (String denied : new String[]{"H", "A", "B"}) assertFalse(custody.beginDelivery("ransom", denied));
        assertTrue(custody.beginDelivery("ransom", "C"));

        var state = new HashMap<>(save);
        state.put(ResearchCustody.KEY, new LinkedHashMap<>(CareerBoard.table(save, "research")));
        sector = CareerEngineFixture.sector(state, visible);
        Global.setSector(sector);
        var memory = sector.getMemoryWithoutUpdate();
        memory.set("$gaRR_ref", new GARansomResearcher());
        memory.set("$gaRR_needToReturn", true);
        var restored = new ResearchCustody(state);
        var observed = controller(state);
        observed.scan();
        assertTrue(restored.deliveryPending("ransom"));
        assertFalse(memory.getBoolean("$gaRR_completed"));
        memory.set("$gaRR_ref", mission);
        observed.scan();
        assertTrue(mission.getResult().success);
        var receipt = restored.get("ransom");
        assertEquals("DELIVERED", receipt.state());
        assertEquals("A", receipt.holder());
        assertEquals("C", receipt.executor());
        observed.scan();
        assertEquals(receipt, restored.get("ransom"));
    }

    @ParameterizedTest @EnumSource(GARansomResearcher.Variation.class)
    void advanceAndRansomStayWithThePayerThroughTwoEscrowTransfers(GARansomResearcher.Variation variant) throws Exception {
        var world = new CoopAcademyVipDeliveryTest.DeliveryWorld();
        SettingsAPI oldSettings = Global.getSettings();
        Global.setSector(world.sector);
        Global.setSettings(CoopAcademyVipDeliveryTest.DeliveryWorld.settings());
        try {
            var coordinates = new Vector2f(21000, 0);
            var station = ApiProxies.proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getLocation" -> coordinates;
                case "getContainingLocation" -> world.geography.loc;
                case "isAlive" -> true;
                default -> null;
            });
            var academy = world.market("original-academy", station, ApiProxies.memory(new HashMap<>()));
            var issuer = world.person("issuer", "independent", academy);
            var captor = world.person("original-captor", "hegemony", world.port);
            var mission = ransom(world, variant, issuer, captor);
            var rewards = new NativeMissionRewardFixture(actor -> world.local = actor);
            rewards.tick();
            String id = "ransom";
            world.dock = "A";
            var hostLedger = new CareerTransfers(world.saved, "H");
            var original = world.authority(hostLedger);
            original.scan();

            var clientSave = new HashMap<String, Object>();
            new AcademyAdvances(world.sector, hostLedger).accepted(id, "A", mission);
            new AcademyAdvances(world.sector, hostLedger).accepted(id, "B", mission);
            var advance = hostLedger.pending("A").get(0);
            assertEquals(18000, advance.quantity());
            settle(world, clientSave, hostLedger, advance);
            assertEquals(18000, world.balances.get("A").get());
            assertTrue(hostLedger.pending("B").isEmpty());
            String pay = "MISSION_FIELD.gaRR.GO_TO_MARKET.18000";
            var quote = world.card(original, "A", id, pay);
            original.execute("B", quote, pay);
            assertFalse(world.flags.getBoolean("$gaRR_needToReturn"));
            assertTrue(original.execute("A", quote, pay).contains("等待回执"));
            original.scan();
            var debit = hostLedger.pending("A").get(0);
            assertEquals(-18000, debit.quantity());
            var restarted = world.authority(new CareerTransfers(world.saved, "H"));
            restarted.scan();
            assertEquals(List.of(debit), hostLedger.pending("A"));
            settle(world, clientSave, hostLedger, debit);
            restarted.scan();
            assertEquals(0, world.balances.get("A").get());
            assertEquals(GARansomResearcher.Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            assertTrue(world.flags.getBoolean("$gaRR_needToReturn"));

            world.present.remove("A");
            world.now = 5;
            restarted.scan();
            world.now = 10;
            assertTrue(restarted.execute("B", world.card(restarted, "B", id, "ESCROW"), "ESCROW").contains("托管"));
            world.present.remove("B");
            world.now = 15;
            restarted.scan();
            world.now = 20;
            var restored = world.authority(new CareerTransfers(world.saved, "H"));
            restored.scan();
            assertTrue(restored.execute("C", world.card(restored, "C", id, "ESCROW"), "ESCROW").contains("托管"));
            var custody = new ResearchCustody(world.saved);
            assertEquals("A", custody.get(id).holder());
            assertEquals("C", custody.get(id).executor());

            String handedIn = "MISSION_FIELD.gaRR.RETURN_TO_ACADEMY.0";
            world.dock = "C";
            assertTrue(restored.cards("C").stream().noneMatch(row -> row.choices().stream().anyMatch(choice -> handedIn.equals(choice.id()))));
            world.dockMarket = academy.getId();
            world.positions.put("C", coordinates);
            restored.scan();
            var receipt = world.card(restored, "C", id, handedIn);
            for (String other : List.of("H", "A", "B")) restored.execute(other, receipt, handedIn);
            assertFalse(world.flags.getBoolean("$gaRR_completed"));
            if (variant == GARansomResearcher.Variation.PIRATE) {
                world.interruptedFlag = "$gaRR_completed";
                assertThrows(IllegalStateException.class, () -> restored.execute("C", receipt, handedIn));
                assertTrue(custody.deliveryPending(id));
            } else {
                assertTrue(restored.execute("C", receipt, handedIn).contains("阶段已确认"));
            }
            var finish = world.authority(new CareerTransfers(world.saved, "H"));
            finish.scan();
            finish.scan();
            assertEquals("DELIVERED", custody.get(id).state());
            assertEquals(GARansomResearcher.Stage.COMPLETED, mission.getCurrentStage());
            assertEquals(6000, mission.getResult().reward);
            assertEquals(6000, world.balances.get("H").get());
            assertTrue(world.standing.isEmpty());
            assertEquals(2, hostLedger.pending("C").size());
            var thirdSave = new HashMap<String, Object>();
            for (var effect : hostLedger.pending("C")) settle(world, thirdSave, hostLedger, effect);
            finish.scan();
            assertEquals(Map.of("C|issuer", .12f, "C|independent", .03f), world.standing);
            for (String actor : List.of("H", "A", "B", "C")) {
                assertTrue(hostLedger.pending(actor).isEmpty());
                assertFalse(new AcademyAdvances(world.sector, hostLedger).owes(actor, "gaRR"));
                if (!actor.equals("H")) assertEquals(0, world.balances.get(actor).get());
            }
            rewards.reconnect("C");
            for (int cycle = 0; cycle < 5; cycle++) rewards.tick();
            for (var amount : world.balances.values()) assertEquals(6000, amount.get());
            rewards.close();
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSettings(oldSettings);
            Global.setSector(sector);
        }
    }

    private static GARansomResearcher ransom(CoopAcademyVipDeliveryTest.DeliveryWorld world,
                                             GARansomResearcher.Variation variant, PersonAPI issuer, PersonAPI captor) throws Exception {
        var mission = new GARansomResearcher();
        var pickup = GARansomResearcher.Stage.GO_TO_MARKET;
        var handIn = GARansomResearcher.Stage.RETURN_TO_ACADEMY;
        mission.setMissionId("gaRR");
        mission.setPersonOverride(issuer);
        mission.setCreditReward(6000);
        mission.setXPReward(0);
        mission.setRepRewardPerson(.12f);
        mission.setRepRewardFaction(.03f);
        mission.setSuccessStage(GARansomResearcher.Stage.COMPLETED);
        mission.connectWithGlobalFlag(pickup, handIn, "$gaRR_needToReturn");
        mission.connectWithGlobalFlag(handIn, GARansomResearcher.Stage.COMPLETED, "$gaRR_completed");
        FourPlayerFieldReviewTest.field(mission, "currentStage", pickup);
        NativeContactProductionLifecycleTest.field(GARansomResearcher.class, mission, "costNormal", 18000);
        NativeContactProductionLifecycleTest.field(GARansomResearcher.class, mission, "variation", variant);
        mark(mission, pickup, captor, "$gaRR_contact");
        mark(mission, handIn, issuer, "$gaRR_returnHere");
        world.flags.set("$gaRR_ref", mission);
        world.saved.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("ransom", mission)));
        CareerBoard.table(world.saved, "owners").put("ransom", "A");
        world.intel.add(mission);
        return mission;
    }

    private static void mark(BaseHubMission mission, Object stage, PersonAPI person, String flag) {
        var marker = new ImportanceData();
        marker.flag = flag;
        marker.person = person;
        marker.memory = person.getMemoryWithoutUpdate();
        marker.memory.set(flag, true);
        mission.getData(stage).important.add(marker);
    }

    private static void settle(CoopAcademyVipDeliveryTest.DeliveryWorld world, Map<String, Object> clientSave,
                               CareerTransfers ledger, CareerTransfers.Effect effect) {
        world.local = effect.player();
        try {
            var fleet = world.fleets.get(effect.player());
            assertEquals("APPLIED", new CareerTransfers(clientSave, effect.player()).apply(effect.player(), effect, fleet));
            assertEquals("APPLIED", new CareerTransfers(clientSave, effect.player()).apply(effect.player(), effect, fleet));
            ledger.acknowledge(effect.player(), effect.id(), "APPLIED");
        } finally {
            world.local = "H";
        }
    }

    @Test
    void successfulNativeStageWithoutAuthorizedSubmissionCannotCloseGuestEscrow() {
        var vip = new Vip();
        register("vip", vip);
        sector.getMemoryWithoutUpdate().set(CoopAcademyVipDelivery.REFERENCE, vip);
        var custody = new ResearchCustody(save);
        custody.observe("vip", "DELIVER_VIP", true, true, "H");
        assertFalse(CoopAcademyVipDelivery.blocksLocalCompletion(sector));
        var offline = custody.presence("vip", false, 1);
        assertTrue(custody.take("vip", offline.version(), "B", 6, 5));
        assertTrue(CoopAcademyVipDelivery.blocksLocalCompletion(sector));
        vip.completed(true);
        controller(save).scan();
        assertEquals("ESCROW", custody.get("vip").state());
        assertEquals("B", custody.get("vip").executor());
    }

    @Test
    void verifiedVipFailureRetiresEscrowDeliveryAndPreservesTheOriginalReceipt() {
        for (GADeliverVIP.Stage failed : new GADeliverVIP.Stage[]{
                GADeliverVIP.Stage.FAILED, GADeliverVIP.Stage.FAILED_DECIV}) {
            var vip = new Vip();
            register("vip", vip);
            var custody = new ResearchCustody(save);
            CareerBoard.table(save, "research").clear();
            CareerBoard.table(save, ResearchCustody.VIP_FAILURE_ORIGINS).clear();
            custody.observe("vip", "DELIVER_VIP", true, true, "A");
            var absent = custody.presence("vip", false, 1);
            assertTrue(custody.take("vip", absent.version(), "B", 6, 5));
            assertTrue(custody.beginDelivery("vip", "B"));
            var original = custody.get("vip");

            vip.failed(failed, false);
            controller(save).scan();
            assertEquals(original, custody.get("vip"));
            assertFalse(CareerBoard.table(save, ResearchCustody.VIP_FAILURE_ORIGINS).containsKey("vip"));

            vip.failed(failed, true);
            controller(save).scan();
            var retired = custody.get("vip");
            assertEquals(failed.name(), retired.stage());
            assertEquals("FAILED", retired.state());
            assertEquals("A", retired.holder());
            assertEquals("B", retired.executor());
            assertFalse(retired.deliveryPending());
            assertFalse(custody.beginDelivery("vip", "A"));
            assertFalse(custody.beginDelivery("vip", "B"));
            assertFalse(custody.canTake(retired, "C", 100, 5));
            assertEquals(original, ResearchCustody.Entry.from(
                    CareerBoard.table(save, ResearchCustody.VIP_FAILURE_ORIGINS).get("vip")));
            controller(save).scan();
            assertEquals(retired, new ResearchCustody(save).get("vip"));
        }
    }

    private NativeCareerMissions controller(Map<String, Object> state) {
        return new NativeCareerMissions(sector, "H", player -> false, () -> 6, () -> 5,
                new CareerTransfers(state, "fixture"), null, (player, market) -> false);
    }

    private void register(String id, IntelInfoPlugin mission) {
        save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of(id, mission)));
    }

    private static final class Vip extends GADeliverVIP {
        Vip() {
            currentStage = Stage.DELIVER_VIP;
        }

        void completed(boolean nowEnding) {
            currentStage = Stage.COMPLETED;
            result = new HubMissionResult();
            result.success = true;
            ending = nowEnding;
        }

        void failed(Stage stage, boolean nowEnding) {
            currentStage = stage;
            result = new HubMissionResult();
            result.success = false;
            ending = nowEnding;
        }
    }

    private static final class Artifact extends GADerelictArtifact {
        void completed() {
            currentStage = Stage.COMPLETED;
            result = new HubMissionResult();
            result.success = true;
            ended = true;
        }
    }
}
