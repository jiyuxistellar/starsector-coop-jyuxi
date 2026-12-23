package coop.career;

import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.impl.campaign.graid.DisruptIndustryRaidObjectivePluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry;
import com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import coop.colony.CoopRaidOutcomeSync;
import exerelin.campaign.intel.missions.Nex_DisruptIndustry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexIndustryDisruptionTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyTheAssigneeDisruptingTheRightIndustryBeforeTheDeadlineEarnsTheOriginalReward(boolean expired) throws Exception {
        try (var world = new NativeTacticalBombardmentTest.World()) {
            var mission = originalContract(world);
            world.board();
            String id = NativeCareerMissions.savedIdentity(world.sector, mission);
            var rooms = NexTacticalBombardmentTest.reopen(world);
            var offer = rooms.cards("H").stream().filter(card -> card.id().equals(NexMissionWork.PREFIX + id)).findFirst().orElseThrow();
            assertEquals("执行权与报酬已交给该玩家", rooms.execute("H", offer, "give." + CareerBoard.hash("A")));
            assertFalse(world.listeners.contains(mission));

            var port = world.target;
            port.allowCivilianRaid = true;
            var shortRaid = disrupt(port, port.base, "A", 1, "1");
            assertTrue(port.days > 0f && port.days < 30f);
            rooms.raid("A", shortRaid);
            var outsider = disrupt(port, port.base, "B", 8, "1");
            float preexisting = port.days;
            assertTrue(preexisting >= 30f);
            rooms.raid("A", outsider);
            rooms.raid("B", outsider);
            var wrongIndustry = disrupt(port, port.civilian, "A", 8, "2");
            assertEquals(List.of("farming"), wrongIndustry.industries().stream().map(CoopRaidOutcomeSync.IndustryState::industryId).toList());
            assertEquals(preexisting, port.days);
            rooms.raid("A", wrongIndustry);
            assertEquals(Stage.DISRUPT, mission.getCurrentStage());
            assertFalse(port.market.getMemoryWithoutUpdate().getBoolean("$nex_dcom_raidedTargetIndustry"));
            assertTrue(world.transfers().pending("A").isEmpty());

            rooms.release();
            rooms = NexTacticalBombardmentTest.reopen(world);
            if (expired) FourPlayerFieldReviewTest.field(mission, "elapsed", BaseDisruptIndustry.MISSION_DAYS + 1);
            port.days = 0;
            var assignedRaid = disrupt(port, port.base, "A", 8, "3");
            assertTrue(port.days >= 30f);
            rooms.raid("B", assignedRaid);
            rooms.raid("A", assignedRaid);
            rooms.release();
            NexTacticalBombardmentTest.reopen(world).raid("A", assignedRaid);
            var credits = world.transfers().pending("A").stream().filter(effect -> "CREDITS".equals(effect.kind())).toList();
            if (expired) {
                assertEquals(Stage.DISRUPT, mission.getCurrentStage());
                assertFalse(port.market.getMemoryWithoutUpdate().getBoolean("$nex_dcom_raidedTargetIndustry"));
                assertTrue(credits.isEmpty());
            } else {
                assertEquals(Stage.COMPLETED, mission.getCurrentStage());
                assertTrue(mission.getResult().success);
                assertTrue(port.market.getMemoryWithoutUpdate().getBoolean("$nex_dcom_raidedTargetIndustry"));
                assertEquals(1, credits.size());
                world.applyPayoutOnce(credits.get(0));
            }
            assertTrue(world.transfers().pending("B").isEmpty());
            assertTrue(world.transfers().pending("H").isEmpty());
        }
    }

    private Nex_DisruptIndustry originalContract(NativeTacticalBombardmentTest.World world) throws Exception {
        var mission = new Nex_DisruptIndustry();
        assertTrue(NexMilitaryContract.supported(mission));
        assertFalse(NativeRaidAssignments.supported(mission));
        mission.setMissionId("nex_dcom");
        mission.setPersonOverride(world.originalContact());
        mission.setSuccessStage(Stage.COMPLETED);
        mission.setFailureStage(Stage.FAILED);
        mission.setTimeLimit(Stage.FAILED, BaseDisruptIndustry.MISSION_DAYS, null);
        mission.setCreditReward(80_000);
        mission.setRepPersonChangesVeryLow();
        mission.setRepFactionChangesTiny();
        NativeContactProductionLifecycleTest.field(BaseDisruptIndustry.class, mission, "market", world.target.market);
        NativeContactProductionLifecycleTest.field(BaseDisruptIndustry.class, mission, "industry", world.target.base);
        NativeContactProductionLifecycleTest.field(BaseDisruptIndustry.class, mission, "disruptDays", 30);
        FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.DISRUPT);
        world.intel.add(mission);
        world.listeners.add(mission);
        return mission;
    }

    private CoopRaidOutcomeSync.Outcome disrupt(NativeTacticalBombardmentTest.Target port, Industry industry,
                                                String seat, int marines, String round) {
        var target = new DisruptIndustryRaidObjectivePluginImpl(port.market, industry);
        target.setMarinesAssigned(marines);
        var nativeRound = new MarketCMD.TempData();
        nativeRound.objectives.add(target);
        var report = proxy(TextPanelAPI.class, (method, args) -> null);
        assertTrue(target.performRaid(null, new Random(31), 1, report) > 0);
        var witness = CoopRaidOutcomeSync.captureOutcome(seat + ":" + round, seat, CoopRaidOutcomeSync.Kind.RAID_DISRUPT,
                port.market, nativeRound, industry);
        return CoopRaidOutcomeSync.decode(witness.encode());
    }
}
