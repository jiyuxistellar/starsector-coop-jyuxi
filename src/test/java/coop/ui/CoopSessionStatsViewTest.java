package coop.ui;

import coop.stats.CoopSessionStats;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopSessionStatsViewTest {

    private static final String HOST = "host-id";
    private static final String GUEST = "guest-id";

    /**
     * The markers the plan forbids. "No per-row leader highlight" is the one presentation element the
     * co-op corpus documents a behavioural pathology for, so it is asserted against the whole page
     * rather than trusted to review.
     */
    private static final List<String> LEADER_MARKERS =
            List.of("*", "★", "▲", "●", "✓", "leader", "winner", "1st", "#1");

    // ---- empty state -----------------------------------------------------------------------------

    @Test
    void nullStatsRenderTheNoDataLine() {
        CoopSessionStatsView view = CoopSessionStatsView.of(null, null);

        assertFalse(view.hasData());
        assertEquals(List.of(CoopSessionStatsView.NO_DATA_LINE), view.headline());
        assertTrue(view.cards().isEmpty());
        assertTrue(view.sections().isEmpty());
        assertTrue(view.footer().isEmpty());
    }

    @Test
    void emptyStatsRenderTheNoDataLine() {
        assertFalse(CoopSessionStatsView.of(new CoopSessionStats(), Set.of()).hasData());
    }

    // ---- columns ---------------------------------------------------------------------------------

    @Test
    void columnsAreHostFirstThenJoinOrderThenTeam() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of());

        assertEquals(List.of("Ayo", "Partner", CoopSessionStatsView.TEAM_COLUMN),
                view.columnHeaders());
    }

    @Test
    void columnOrderIgnoresWhoIsAheadOnAnyStat() {
        // The guest leads on every stat here; the column order must not budge.
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.notePlayer(GUEST, "Partner");
        stats.noteBattle(GUEST, true);
        stats.noteDistance(GUEST, 99_999f);
        stats.noteNetWorth(GUEST, 5_000_000L);

        assertEquals(List.of("Ayo", "Partner", CoopSessionStatsView.TEAM_COLUMN),
                CoopSessionStatsView.of(stats, Set.of()).columnHeaders());
    }

    @Test
    void aDisconnectedPlayerColumnSaysAwayAndKeepsItsNumbers() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of(GUEST));

        assertEquals(List.of("Ayo", "Partner" + CoopSessionStatsView.AWAY_SUFFIX,
                CoopSessionStatsView.TEAM_COLUMN), view.columnHeaders());
        // "away", never blank: the guest's battles are still shown.
        assertEquals("3", cell(view, "战斗", "参加战斗次数", 1));
    }

    // ---- table -----------------------------------------------------------------------------------

    @Test
    void theFourNamedSectionsAreAlwaysPresentInOrder() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of());

        assertEquals(List.of("战斗", "探索", "交易", "殖民地"),
                view.sections().stream().map(CoopSessionStatsView.Section::title).toList());
    }

    @Test
    void everyRowHasOneCellPerPlayerPlusTheTeamColumn() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of());
        int expected = view.columnHeaders().size();

        for (CoopSessionStatsView.Section section : view.sections()) {
            for (CoopSessionStatsView.Row row : section.rows()) {
                assertEquals(expected, row.cells().size(), row.label());
            }
        }
    }

    @Test
    void teamCellsAggregateBySumMaxOrUnionAsAppropriate() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of());

        assertEquals("10", teamCell(view, "战斗", "参加战斗次数"));
        assertEquals("6", teamCell(view, "战斗", "赢得战斗次数"));
        // Systems visited is a union, not a sum: corvus is shared, so 2 + 2 is 3.
        assertEquals("3", teamCell(view, "探索", "访问星系"));
        // Best single trade is a maximum, not a sum.
        assertEquals("250,000", teamCell(view, "交易", "最大单笔交易"));
        assertEquals("1,111,110", teamCell(view, "交易", "净资产"));
        assertEquals("3", teamCell(view, "殖民地", "建立殖民地"));
    }

    @Test
    void teamOwnedRowsShowNoPerPlayerNumber() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of());

        assertEquals(CoopSessionStatsView.NOT_APPLICABLE, cell(view, "战斗", "摧毁舰队", 0));
        assertEquals(CoopSessionStatsView.NOT_APPLICABLE, cell(view, "战斗", "摧毁舰队", 1));
        assertEquals("9", teamCell(view, "战斗", "摧毁舰队"));
        assertEquals(CoopSessionStatsView.NOT_APPLICABLE, cell(view, "探索", "回收战利品", 0));
        assertEquals("11", teamCell(view, "探索", "回收战利品"));
        assertEquals(CoopSessionStatsView.NOT_APPLICABLE, cell(view, "殖民地", "控制殖民地", 0));
        assertEquals("4", teamCell(view, "殖民地", "控制殖民地"));
    }

    // ---- headline --------------------------------------------------------------------------------

    @Test
    void theHeadlineIsTeamFirst() {
        List<String> headline = CoopSessionStatsView.of(rich(), Set.of()).headline();

        assertEquals(4, headline.size());
        assertTrue(headline.get(0).startsWith("已进行天数：64.3"), headline.get(0));
        assertEquals("共同飞行时间：1小时12分", headline.get(1));
        assertEquals("战斗：10 场，胜利 6 场", headline.get(2));
        assertEquals("上次损失舰船后经过天数：4.3", headline.get(3));
    }

    @Test
    void theHeadlineHasNoLossRowAtAllWhenNothingHasBeenLost() {
        // "本次联机没有损失舰船。" already lives in the ledger; the headline should not repeat it.
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.noteDaysElapsed(3f);

        List<String> headline = CoopSessionStatsView.of(stats, Set.of()).headline();

        assertEquals(3, headline.size());
        assertTrue(headline.stream().noneMatch(line -> line.contains("hull")), headline.toString());
    }

    // ---- record cards ----------------------------------------------------------------------------

    @Test
    void allFiveCardsAppearOnceEverythingClearsItsFloorAndOneIsTeamOwned() {
        List<CoopSessionStatsView.Card> cards = CoopSessionStatsView.of(rich(), Set.of()).cards();

        assertEquals(List.of("长途跋涉", "最佳交易", "探索者", "老兵", "协作"),
                cards.stream().map(CoopSessionStatsView.Card::title).toList());
        assertEquals(1, cards.stream().filter(CoopSessionStatsView.Card::team).count());
        assertTrue(cards.stream().anyMatch(card -> card.team()
                && CoopSessionStatsView.TEAM_COLUMN.equals(card.holders())));
    }

    @Test
    void everyCardPrintsItsOwnCriterion() {
        for (CoopSessionStatsView.Card card : CoopSessionStatsView.of(rich(), Set.of()).cards()) {
            assertFalse(card.criterion().isBlank(), card.title());
            assertTrue(card.line().contains(card.criterion()), card.title());
        }
    }

    @Test
    void cardsBelowTheirFloorAreSuppressed() {
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.noteDistance(HOST, CoopSessionStatsView.DISTANCE_FLOOR_SU - 1f);
        stats.noteTrade(HOST, "jangala_market", CoopSessionStatsView.TRADE_FLOOR_CREDITS - 1L);
        stats.noteSystemVisited(HOST, "corvus");
        stats.noteSystemVisited(HOST, "askonia");
        stats.noteBattle(HOST, true);
        stats.noteBattle(HOST, true);
        stats.noteTogether(CoopSessionStatsView.TOGETHER_FLOOR_SECONDS - 1f);

        assertTrue(CoopSessionStatsView.of(stats, Set.of()).cards().isEmpty());
    }

    @Test
    void aCardAppearsExactlyAtItsFloor() {
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.noteDistance(HOST, CoopSessionStatsView.DISTANCE_FLOOR_SU);

        List<CoopSessionStatsView.Card> cards = CoopSessionStatsView.of(stats, Set.of()).cards();

        assertEquals(1, cards.size());
        assertEquals("长途跋涉", cards.get(0).title());
        assertEquals("1,000 su", cards.get(0).value());
    }

    @Test
    void aTiePrintsBothNames() {
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.notePlayer(GUEST, "Partner");
        stats.noteDistance(HOST, 5_000f);
        stats.noteDistance(GUEST, 5_000f);

        CoopSessionStatsView.Card card = CoopSessionStatsView.of(stats, Set.of()).cards().get(0);

        assertEquals("Ayo" + CoopSessionStatsView.TIE_JOIN + "Partner", card.holders());
    }

    @Test
    void aClearWinnerIsNamedAlone() {
        CoopSessionStatsView.Card card = CoopSessionStatsView.of(rich(), Set.of()).cards().get(0);

        assertEquals("Ayo", card.holders());
        assertEquals("12,346 su", card.value());
    }

    // ---- ledger and footer -----------------------------------------------------------------------

    @Test
    void theLedgerReadsNewestFirstAndNamesTheHullSystemCauseAndOwner() {
        List<String> ledger = CoopSessionStatsView.of(rich(), Set.of()).ledger();

        assertEquals(2, ledger.size());
        assertEquals("第 60.0 天：Eagle (cruiser) 在Hybrasil损失 - 被摧毁 - Partner",
                ledger.get(0));
        assertEquals("第 12.0 天：Wolf (frigate) 在Corvus损失 - 被摧毁 - Ayo", ledger.get(1));
    }

    @Test
    void anEmptyLedgerStillSaysSomething() {
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.noteSalvage();

        assertEquals(List.of("本次联机没有损失舰船。"),
                CoopSessionStatsView.of(stats, Set.of()).ledger());
    }

    @Test
    void noHullsLostAppearsExactlyOnceOnTheWholePage() {
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.noteDaysElapsed(3f);

        long occurrences = CoopSessionStatsView.of(stats, Set.of()).allLines().stream()
                .filter(line -> line.equals("本次联机没有损失舰船。"))
                .count();

        assertEquals(1, occurrences);
    }

    @Test
    void theFooterStatesAnAttributionRuleForEveryStatGroup() {
        List<String> footer = CoopSessionStatsView.of(rich(), Set.of()).footer();

        assertEquals(13, footer.size());
        for (String subject : List.of("战斗：", "摧毁舰队：", "损失舰船：", "航行距离：",
                "访问星系：", "回收战利品：", "净资产：", "最大单笔交易：",
                "交易市场数量：", "领取任务：", "殖民地：",
                "共同飞行时间：")) {
            assertTrue(footer.stream().anyMatch(line -> line.startsWith(subject)), subject);
        }
        for (String line : footer) {
            assertTrue(line.endsWith("。"), line);
        }
    }

    @Test
    void theFooterStatesWhatIsActuallyMeasuredNotAnAspiration() {
        List<String> footer = CoopSessionStatsView.of(rich(), Set.of()).footer();

        assertTrue(footer.stream().anyMatch(line -> line.startsWith("净资产：")
                        && line.contains("玩家信用点") && line.contains("不包含舰队价值")),
                footer.toString());
        assertTrue(footer.stream().anyMatch(line -> line.startsWith("航行距离：")
                        && line.contains("每秒采样一次") && !line.contains("每帧")),
                footer.toString());
        // The tally is an id equality on the containing location, and hyperspace is one location, so
        // "same star system" promised a stricter rule than the sampler applies.
        assertTrue(footer.stream().anyMatch(line -> line.startsWith("共同飞行时间：")
                        && line.contains("同一地点") && line.contains("包含超空间")
                        && line.contains("共享游戏时间运行")
                        && !line.contains("星系本身") && !line.contains("传感器")),
                footer.toString());
        assertTrue(footer.stream().anyMatch(line -> line.contains("无法统计加入者数据")
                        && line.contains("网络消息尚未传递价格")),
                footer.toString());
    }

    // ---- the rule that matters -------------------------------------------------------------------

    @Test
    void noLeaderMarkerAppearsAnywhereOnThePage() {
        // A page where the host beats the guest on every single stat is the case a leader highlight
        // would show up in.
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of(GUEST));

        for (String line : view.allLines()) {
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            for (String marker : LEADER_MARKERS) {
                assertFalse(lower.contains(marker.toLowerCase(java.util.Locale.ROOT)),
                        "leader marker '" + marker + "' in: " + line);
            }
        }
    }

    @Test
    void everyTableCellIsThePlainValueWithNoDecoration() {
        CoopSessionStatsView view = CoopSessionStatsView.of(rich(), Set.of());

        for (CoopSessionStatsView.Section section : view.sections()) {
            for (CoopSessionStatsView.Row row : section.rows()) {
                for (String cell : row.cells()) {
                    assertEquals(cell.trim(), cell, row.label());
                    assertFalse(cell.isEmpty(), row.label());
                }
            }
        }
    }

    // ---- formatting ------------------------------------------------------------------------------

    @Test
    void durationsUseAtMostTwoUnits() {
        assertEquals("45 秒", CoopSessionStatsView.formatDuration(45f));
        assertEquals("12分30秒", CoopSessionStatsView.formatDuration(750f));
        assertEquals("1小时12分", CoopSessionStatsView.formatDuration(4_321.5f));
        assertEquals("0 秒", CoopSessionStatsView.formatDuration(-5f));
    }

    @Test
    void numbersAreGroupedAndLocaleIndependent() {
        assertEquals("1,234,567", CoopSessionStatsView.formatCredits(1_234_567L));
        assertEquals("12,346 su", CoopSessionStatsView.formatDistance(12_345.5f));
        assertEquals("0 su", CoopSessionStatsView.formatDistance(-3f));
        assertEquals("64.3", CoopSessionStatsView.formatDays(64.25f));
    }

    // ---- fixtures --------------------------------------------------------------------------------

    private static CoopSessionStats rich() {
        CoopSessionStats stats = new CoopSessionStats();
        stats.notePlayer(HOST, "Ayo");
        stats.notePlayer(GUEST, "Partner");

        for (int i = 0; i < 7; i++) {
            stats.noteBattle(HOST, i < 5);
        }
        for (int i = 0; i < 3; i++) {
            stats.noteBattle(GUEST, i < 1);
        }
        stats.noteDistance(HOST, 12_345.5f);
        stats.noteDistance(GUEST, 2_000f);
        stats.noteNetWorth(HOST, 987_654L);
        stats.noteNetWorth(GUEST, 123_456L);
        stats.noteTrade(HOST, "jangala_market", 250_000L);
        stats.noteTrade(HOST, "kazeron_market", 1_000L);
        stats.noteTrade(GUEST, "jangala_market", 9_000L);
        for (int i = 0; i < 4; i++) {
            stats.noteMissionClaimed(HOST);
        }
        stats.noteMissionClaimed(GUEST);
        stats.noteSystemVisited(HOST, "corvus");
        stats.noteSystemVisited(HOST, "askonia");
        stats.noteSystemVisited(HOST, "hybrasil");
        stats.noteSystemVisited(GUEST, "corvus");
        stats.noteSystemVisited(GUEST, "hybrasil");
        stats.noteColonyFounded(HOST);
        stats.noteColonyFounded(HOST);
        stats.noteColonyFounded(GUEST);
        stats.noteColoniesHeld(4);
        stats.noteFleetsDestroyed(9);
        for (int i = 0; i < 11; i++) {
            stats.noteSalvage();
        }
        stats.noteTogether(4_321.5f);
        stats.noteDaysElapsed(64.25f);
        stats.noteShipLost(HOST, "Wolf", "frigate", "Corvus", 12f, "destroyed");
        stats.noteShipLost(GUEST, "Eagle", "cruiser", "Hybrasil", 60f, "destroyed");
        return stats;
    }

    private static String cell(CoopSessionStatsView view, String section, String label, int column) {
        return row(view, section, label).cells().get(column);
    }

    private static String teamCell(CoopSessionStatsView view, String section, String label) {
        List<String> cells = row(view, section, label).cells();
        return cells.get(cells.size() - 1);
    }

    private static CoopSessionStatsView.Row row(CoopSessionStatsView view, String section,
                                                String label) {
        return view.sections().stream()
                .filter(s -> s.title().equals(section))
                .flatMap(s -> s.rows().stream())
                .filter(r -> r.label().equals(label))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row " + section + "/" + label));
    }
}
