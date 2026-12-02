package coop.career;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.comm.CommMessageAPI.MessageClickAction;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCareerIntelPendingTest {
    @Test
    void positiveCountIsAnUpdateOnTheSameClickablePersistentIntel() {
        CoopCareerIntel intel = new CoopCareerIntel();
        List<String> bullets = new ArrayList<>();
        TooltipMakerAPI tooltip = (TooltipMakerAPI) Proxy.newProxyInstance(
                TooltipMakerAPI.class.getClassLoader(), new Class<?>[]{TooltipMakerAPI.class}, (proxy, method, args) -> {
                    assertEquals("addPara", method.getName());
                    bullets.add((String) args[0]);
                    return null;
                });
        CampaignUIAPI ui = campaignUi(args -> {
            assertSame(intel, args[0]);
            assertSame(MessageClickAction.INTEL_TAB, args[1]);
            assertSame(intel, args[2]);
            assertTrue(intel.isSendingUpdate());
            intel.addBulletPoints(tooltip, CoopCareerIntel.ListInfoMode.MESSAGES, true, Color.WHITE, 3f);
        });

        assertTrue(intel.announcePendingRewards(ui, 2));
        assertEquals(List.of("有 2 项战后事项待处理"), bullets);
        assertFalse(intel.isSendingUpdate());
        assertEquals("待处理战后／剧情事项", intel.getName());
        intel.addBulletPoints(tooltip, CoopCareerIntel.ListInfoMode.INTEL, false, Color.WHITE, 3f);
        assertEquals(1, bullets.size());
    }

    @Test
    void zeroNeverPostsAndFailedPostingClearsTheTransientCount() {
        CoopCareerIntel intel = new CoopCareerIntel();
        CampaignUIAPI ui = campaignUi(args -> { throw new IllegalStateException("feed closed"); });
        assertFalse(intel.announcePendingRewards(null, 2));
        assertFalse(intel.announcePendingRewards(ui, 0));
        assertThrows(IllegalStateException.class, () -> intel.announcePendingRewards(ui, 2));
        assertFalse(intel.isSendingUpdate());
    }

    @Test
    void closedNativeStageLinksToExistingIntelWithoutClaimingAnAward() {
        CoopCareerIntel intel = new CoopCareerIntel();
        List<String> bullets = new ArrayList<>();
        TooltipMakerAPI tooltip = (TooltipMakerAPI) Proxy.newProxyInstance(
                TooltipMakerAPI.class.getClassLoader(), new Class<?>[]{TooltipMakerAPI.class}, (proxy, method, args) -> {
                    assertEquals("addPara", method.getName());
                    bullets.add((String) args[0]);
                    return null;
                });
        CampaignUIAPI ui = campaignUi(args -> {
            assertSame(intel, args[0]);
            assertSame(MessageClickAction.INTEL_TAB, args[1]);
            assertSame(intel, args[2]);
            intel.addBulletPoints(tooltip, CoopCareerIntel.ListInfoMode.MESSAGES, true, Color.WHITE, 3f);
        });

        assertFalse(intel.announceClosedNativeStage(null));
        assertTrue(intel.announceClosedNativeStage(ui));
        assertEquals(List.of("上一会话有原生战后事项待核对。可在此查看已核定的结算。"), bullets);
        assertFalse(intel.isSendingUpdate());
    }

    @Test
    void redrawKeepsRoundRewardsInOrderOnceThenRendersUnmatchedRewardsAndPlayerActions() {
        var one = new coop.rewards.CoopSharedRewardService.PendingPool("one", "战利品 50%", "领取 A", "r1");
        var other = new coop.rewards.CoopSharedRewardService.PendingPool("two", "补给", "领取 B", "r2");
        var followup = new CoopRecoveryOnly.Followup(null, "r1", List.of("PURSUE"), "", "", "", List.of(), java.util.Map.of(), "");
        var action = new CareerBoard.Choice("TAKE", "接手此任务");
        var card = CareerBoard.Card.of("id", 2, "学院", "进度 50%", "guest", "", "进行中", "v", List.of(action));
        var view = new CareerPendingView("guest", "", List.of(other, one), List.of(followup, followup), List.of(),
                List.of(new CareerPendingView.Row(card, List.of(action))));
        var lines = new ArrayList<String>();
        var labels = new ArrayList<String>();
        var info = (TooltipMakerAPI) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{TooltipMakerAPI.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("addPara")) lines.add((String) args[0]);
                    if (method.getName().equals("addButton")) labels.add((String) args[0]);
                    return null;
                });
        CoopCareerIntel.renderBoard(info, 460, false, view);
        assertEquals(List.of("仅看我可处理的事项", "领取 A", "领取 B", "接手此任务"), labels);
        assertEquals(List.of("旧战后阶段 · 待核对", "原来可选 · 亲自追击", "同一轮已核定结算 · 战利品 50%%",
                "旧战后阶段 · 待核对", "原来可选 · 亲自追击", "战后结算 · 补给", "学院 · 进行中", "进度 50%%", "归属玩家 你"), lines);
    }

    private static CampaignUIAPI campaignUi(java.util.function.Consumer<Object[]> message) {
        return (CampaignUIAPI) Proxy.newProxyInstance(
                CampaignUIAPI.class.getClassLoader(), new Class<?>[]{CampaignUIAPI.class}, (proxy, method, args) -> {
                    assertEquals("addMessage", method.getName());
                    message.accept(args);
                    return null;
                });
    }
}
