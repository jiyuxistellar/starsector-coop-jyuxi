package coop.save;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The wrong-campaign decision, branch by branch.
 *
 * <p>Two properties are asserted everywhere rather than in one place: the guard never produces a
 * notice it has no evidence for (that is what makes it safe to leave on), and every notice it does
 * produce names a concrete next action. A dialog that says only "wrong campaign" is the failure mode
 * this exists to avoid.
 */
class CoopCampaignGuardTest {

    private static CoopSaveIndexSchema.Row row(String campaignId) {
        return new CoopSaveIndexSchema.Row(campaignId, "save_Kaz_9f2", "Kaz Alba", 12, 5_000L,
                "Cycle 206, Kerenth 12", 1_700_000_000_000L, Boolean.TRUE, "GUEST", "MN-42",
                "normal", "mixed");
    }

    private static final List<CoopSaveIndexSchema.Row> INDEX = List.of(row("camp-invited"));

    // ---- load ----------------------------------------------------------------------------------

    @Test
    void nothingIsSaidWhenTheLauncherNamedNoCampaign() {
        assertTrue(CoopCampaignGuard.onLoad("", "camp-other", INDEX).silent());
        assertTrue(CoopCampaignGuard.onLoad(null, "camp-other", INDEX).silent());
    }

    @Test
    void nothingIsSaidWhenTheLoadedSaveIsTheInvitedOne() {
        assertTrue(CoopCampaignGuard.onLoad("camp-invited", "camp-invited", INDEX).silent());
        assertTrue(CoopCampaignGuard.onLoad(" camp-invited ", "camp-invited", INDEX).silent());
    }

    @Test
    void anIdLessSaveIsTheWrongSaveWhenTheInviteNamesACampaign() {
        // No campaign id at all is a solo save, or a co-op save from before its first connect. An
        // invite that names a campaign is one that has been seed-locked already, so this save is
        // not it. Only runs under such an invite, so it never warns on an ordinary solo load.
        for (String loaded : new String[] {"", null}) {
            CoopCampaignGuard.Notice notice = CoopCampaignGuard.onLoad("camp-invited", loaded, INDEX);
            assertEquals(CoopCampaignGuard.Kind.WRONG_CAMPAIGN, notice.kind());
            String message = notice.message();
            assertTrue(message.contains("此存档没有联机战役 ID"), message);
            assertTrue(message.contains("Kaz Alba"), message);
            assertTrue(message.contains("仍然可以继续游玩当前战役"), message);
        }
        assertEquals(CoopCampaignGuard.Kind.WRONG_CAMPAIGN_NO_SAVE,
                CoopCampaignGuard.onLoad("camp-invited", "", List.of()).kind());
    }

    @Test
    void aDifferentCampaignNamesTheSaveToLoadWhenTheIndexKnowsOne() {
        CoopCampaignGuard.Notice notice =
                CoopCampaignGuard.onLoad("camp-invited", "camp-other", INDEX);

        assertEquals(CoopCampaignGuard.Kind.WRONG_CAMPAIGN, notice.kind());
        String message = notice.message();
        assertTrue(message.contains("并非联机邀请指定的战役"), message);
        assertTrue(message.contains("Kaz Alba"), message);
        assertTrue(message.contains("等级 12"), message);
        assertTrue(message.contains("Cycle 206, Kerenth 12"), message);
        assertTrue(message.contains("save_Kaz_9f2"), message);
        // Warn, then proceed: the text has to say the player may carry on.
        assertTrue(message.contains("仍然可以继续游玩当前战役"), message);
    }

    @Test
    void aDifferentCampaignWithNoKnownSaveSaysToStartANewGame() {
        CoopCampaignGuard.Notice notice =
                CoopCampaignGuard.onLoad("camp-invited", "camp-other", List.of());

        assertEquals(CoopCampaignGuard.Kind.WRONG_CAMPAIGN_NO_SAVE, notice.kind());
        assertTrue(notice.message().contains("没有该战役的联机存档"),
                notice.message());
        assertTrue(notice.message().contains("新建战役"), notice.message());
    }

    @Test
    void bothCampaignIdsAreShortenedButStillDistinguishable() {
        CoopCampaignGuard.Notice notice = CoopCampaignGuard.onLoad(
                "aaaaaaaa-1111-2222-3333-444444444444",
                "bbbbbbbb-1111-2222-3333-444444444444", INDEX);

        assertTrue(notice.message().contains("aaaaaaaa..."), notice.message());
        assertTrue(notice.message().contains("bbbbbbbb..."), notice.message());
        assertFalse(notice.message().contains("444444444444"), notice.message());
    }

    // ---- new game ------------------------------------------------------------------------------

    @Test
    void aNewGameIsWarnedAboutWhenTheInvitedCampaignAlreadyHasASaveHere() {
        CoopCampaignGuard.Notice notice =
                CoopCampaignGuard.onNewGame("camp-invited", INDEX, false);

        assertEquals(CoopCampaignGuard.Kind.NEW_GAME_ALREADY_IN_FLIGHT, notice.kind());
        assertTrue(notice.message().contains("已经有该联机邀请对应的战役存档"), notice.message());
        assertTrue(notice.message().contains("Kaz Alba"), notice.message());
        assertTrue(notice.message().contains("重新开始并加入房主当前战役"),
                notice.message());
    }

    @Test
    void theAdoptConsentSilencesTheNewGameWarning() {
        // Adopting is the one gesture that overrides the seed lock, so the warning would be telling
        // the player their deliberate choice will not work, which is both wrong and infuriating.
        assertTrue(CoopCampaignGuard.onNewGame("camp-invited", INDEX, true).silent());
    }

    @Test
    void aNewGameForACampaignWithNoSaveHereIsExactlyWhatTheInviteAskedFor() {
        assertTrue(CoopCampaignGuard.onNewGame("camp-invited", List.of(), false).silent());
        assertTrue(CoopCampaignGuard.onNewGame("", INDEX, false).silent());
        assertTrue(CoopCampaignGuard.onNewGame(null, INDEX, false).silent());
    }

    // ---- the row description -------------------------------------------------------------------

    @Test
    void aRowWithNothingButACampaignIdStillDescribesItself() {
        String described = CoopCampaignGuard.describe(
                new CoopSaveIndexSchema.Row("camp-a", "", "", 0, 0L, "", 0L, null, "", "", "", ""));

        assertEquals("“未命名角色”", described);
    }

    @Test
    void theWallClockStampIsSortableAndLocaleFree() {
        String stamp = CoopCampaignGuard.wallClock(0L);

        assertTrue(stamp.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"), stamp);
    }

    @Test
    void userFacingNoticesUseSimplifiedChinese() {
        String loadNotice = CoopCampaignGuard.onLoad("camp-invited", "camp-other", INDEX).message();
        String newGameNotice = CoopCampaignGuard.onNewGame("camp-invited", INDEX, false).message();
        assertTrue(loadNotice.contains("联机邀请指定的战役"), loadNotice);
        assertTrue(loadNotice.contains("建议加载此存档"), loadNotice);
        assertTrue(newGameNotice.contains("重新开始并加入房主当前战役"), newGameNotice);
        assertTrue(newGameNotice.contains("另一名玩家的进度"), newGameNotice);
    }

}
