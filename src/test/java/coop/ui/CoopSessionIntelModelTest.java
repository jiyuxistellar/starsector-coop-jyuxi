package coop.ui;

import coop.net.CoopConnectionRole;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopSessionIntelModelTest {

    private static CoopSessionIntelModel.LinkSample sample(Integer rtt, int loss, String transport) {
        return new CoopSessionIntelModel.LinkSample(rtt, rtt, loss, true, transport, 0L);
    }

    // ---- record invariants -----------------------------------------------------------------------

    @Test
    void emptyModelIsInactiveAndTotallyNullFree() {
        CoopSessionIntelModel model = CoopSessionIntelModel.empty();

        assertEquals(CoopConnectionRole.NONE, model.localRole());
        assertEquals("", model.sessionState());
        assertEquals("", model.partnerName());
        assertTrue(model.history().isEmpty());
        assertTrue(model.events().isEmpty());
        assertFalse(model.roleActive());
    }

    @Test
    void nullsInTheCanonicalConstructorBecomeSafeDefaults() {
        CoopSessionIntelModel model = new CoopSessionIntelModel(null, null, null, null, null, null,
                null, null, null);

        assertEquals(CoopConnectionRole.NONE, model.localRole());
        assertEquals("", model.sessionState());
        assertEquals("", model.partnerName());
        assertTrue(model.history().isEmpty());
        assertTrue(model.events().isEmpty());
    }

    @Test
    void listsAreDefensivelyCopied() {
        List<CoopSessionIntelModel.Event> events = new ArrayList<>();
        events.add(new CoopSessionIntelModel.Event("刚刚", "Link degraded"));
        CoopSessionIntelModel model = new CoopSessionIntelModel(CoopConnectionRole.HOST, "联机中",
                "partner", null, null, null, List.of(), null, events);

        events.clear();

        assertEquals(1, model.events().size());
        assertThrows(UnsupportedOperationException.class,
                () -> model.events().add(new CoopSessionIntelModel.Event("x", "y")));
    }

    @Test
    void roleActiveTracksTheRole() {
        assertTrue(new CoopSessionIntelModel(CoopConnectionRole.GUEST, "", "", null, null, null,
                List.of(), null, List.of()).roleActive());
        assertFalse(CoopSessionIntelModel.empty().roleActive());
    }

    // ---- formatting ------------------------------------------------------------------------------

    @Test
    void roleTextCoversEveryRoleAndNull() {
        assertEquals("房主", CoopSessionIntelModel.roleText(CoopConnectionRole.HOST));
        assertEquals("加入者", CoopSessionIntelModel.roleText(CoopConnectionRole.GUEST));
        assertEquals("未开始联机", CoopSessionIntelModel.roleText(CoopConnectionRole.NONE));
        assertEquals("未开始联机", CoopSessionIntelModel.roleText(null));
    }

    @Test
    void rttFormattingTreatsNullAndTheWireSentinelAsUnmeasured() {
        assertEquals("42 毫秒", CoopSessionIntelModel.formatRtt(42));
        assertEquals("0 毫秒", CoopSessionIntelModel.formatRtt(0));
        assertEquals(CoopSessionIntelModel.UNKNOWN, CoopSessionIntelModel.formatRtt(null));
        assertEquals(CoopSessionIntelModel.UNKNOWN, CoopSessionIntelModel.formatRtt(-1));
    }

    @Test
    void lossFormattingTreatsNegativeAsUnmeasured() {
        assertEquals("0%", CoopSessionIntelModel.formatLoss(0));
        assertEquals("13%", CoopSessionIntelModel.formatLoss(13));
        assertEquals(CoopSessionIntelModel.UNKNOWN, CoopSessionIntelModel.formatLoss(-1));
    }

    @Test
    void transportWordingMapsTokensAndPassesUnknownsThrough() {
        assertEquals("UDP", CoopSessionIntelModel.describeTransport(CoopSessionIntelModel.TRANSPORT_UDP));
        assertEquals("TCP 回退",
                CoopSessionIntelModel.describeTransport(CoopSessionIntelModel.TRANSPORT_TCP_FALLBACK));
        assertEquals("QUIC", CoopSessionIntelModel.describeTransport("QUIC"));
        assertEquals(CoopSessionIntelModel.UNKNOWN, CoopSessionIntelModel.describeTransport(null));
        assertEquals(CoopSessionIntelModel.UNKNOWN, CoopSessionIntelModel.describeTransport(""));
    }

    @Test
    void udpPathWording() {
        assertEquals("UDP 入站正常", CoopSessionIntelModel.describeUdpPath(true));
        assertEquals("UDP 入站不可用", CoopSessionIntelModel.describeUdpPath(false));
    }

    @Test
    void durationsSwitchFromMillisecondsToSecondsAtOneSecond() {
        assertEquals("0 毫秒", CoopSessionIntelModel.formatDuration(0L));
        assertEquals("999 毫秒", CoopSessionIntelModel.formatDuration(999L));
        assertEquals("1.0 秒", CoopSessionIntelModel.formatDuration(1000L));
        assertEquals("12.3 秒", CoopSessionIntelModel.formatDuration(12_345L));
        assertEquals(CoopSessionIntelModel.UNKNOWN, CoopSessionIntelModel.formatDuration(-1L));
    }

    @Test
    void ageWordingIsCoarseAndClampsNegatives() {
        assertEquals("刚刚", CoopSessionIntelModel.formatAge(-5_000L));
        assertEquals("刚刚", CoopSessionIntelModel.formatAge(4_999L));
        assertEquals("5 秒前", CoopSessionIntelModel.formatAge(5_000L));
        assertEquals("59 秒前", CoopSessionIntelModel.formatAge(59_999L));
        assertEquals("1 分钟前", CoopSessionIntelModel.formatAge(60_000L));
        assertEquals("59 分钟前", CoopSessionIntelModel.formatAge(59L * 60_000L));
        assertEquals("1 小时 5 分钟前", CoopSessionIntelModel.formatAge(65L * 60_000L));
        assertEquals("1 天前", CoopSessionIntelModel.formatAge(25L * 3_600_000L));
    }

    @Test
    void degradedMirrorsTheDoctorThresholds() {
        assertFalse(CoopSessionIntelModel.degraded(null));
        assertFalse(CoopSessionIntelModel.degraded(sample(50, 0, "UDP")));
        assertTrue(CoopSessionIntelModel.degraded(
                sample(CoopSessionIntelModel.DEGRADED_RTT_MILLIS, 0, "UDP")));
        assertTrue(CoopSessionIntelModel.degraded(
                sample(20, CoopSessionIntelModel.DEGRADED_LOSS_PERCENT, "UDP")));
        assertFalse(CoopSessionIntelModel.degraded(sample(null, 0, "UDP")));
    }

    // ---- Phase 29 M2: the cadence tier on the state-stream line ---------------------------------

    @Test
    void theStateStreamLineNamesThePathAndTheRate() {
        assertEquals("UDP 10 Hz", CoopSessionIntelModel.describeStateStream(
                CoopSessionIntelModel.TRANSPORT_UDP, 10));
        assertEquals("TCP 回退 5 Hz", CoopSessionIntelModel.describeStateStream(
                CoopSessionIntelModel.TRANSPORT_TCP_FALLBACK, 5));
        assertEquals(CoopSessionIntelModel.UNKNOWN + " 10 Hz",
                CoopSessionIntelModel.describeStateStream("", 10));
        assertEquals("UDP", CoopSessionIntelModel.describeStateStream(
                CoopSessionIntelModel.TRANSPORT_UDP, 0), "an unset rate says nothing rather than 0 Hz");
    }

    @Test
    void aSampleBuiltWithoutACadenceCarriesTheDefaultTier() {
        assertEquals(CoopSessionIntelModel.DEFAULT_CADENCE_HZ,
                new CoopSessionIntelModel.LinkSample(1, 1, 0, true, "UDP", 0L).cadenceHz());
        assertEquals(5, new CoopSessionIntelModel.LinkSample(1, 1, 0, true, "UDP", 0L, 5).cadenceHz());
    }

    @Test
    void linkSampleNormalisesTransportAndKnowsTheFallback() {
        assertEquals("", new CoopSessionIntelModel.LinkSample(1, 1, 0, true, null, 0L).transport());
        assertTrue(sample(10, 0, CoopSessionIntelModel.TRANSPORT_TCP_FALLBACK).onFallback());
        assertFalse(sample(10, 0, CoopSessionIntelModel.TRANSPORT_UDP).onFallback());
    }

    // ---- sparkline -------------------------------------------------------------------------------

    @Test
    void sparklineScalesBetweenMinAndMax() {
        String line = CoopSessionIntelModel.sparkline(Arrays.asList(0, 50, 100));

        assertEquals(3, line.length());
        assertEquals(CoopSessionIntelModel.SPARK_LEVELS.charAt(0), line.charAt(0));
        assertEquals(CoopSessionIntelModel.SPARK_LEVELS.charAt(
                CoopSessionIntelModel.SPARK_LEVELS.length() / 2), line.charAt(1));
        assertEquals(CoopSessionIntelModel.SPARK_LEVELS.charAt(
                CoopSessionIntelModel.SPARK_LEVELS.length() - 1), line.charAt(2));
    }

    @Test
    void sparklineRendersGapsForMissingSamples() {
        String line = CoopSessionIntelModel.sparkline(Arrays.asList(10, null, 20));

        assertEquals(3, line.length());
        assertEquals(CoopSessionIntelModel.SPARK_GAP, line.charAt(1));
    }

    @Test
    void sparklineWithNoValuesAtAllIsAllGaps() {
        assertEquals("~~~", CoopSessionIntelModel.sparkline(Arrays.asList(null, null, null)));
        assertEquals("", CoopSessionIntelModel.sparkline(List.of()));
        assertEquals("", CoopSessionIntelModel.sparkline(null));
    }

    @Test
    void flatSeriesRendersAtTheLowestLevel() {
        assertEquals("___", CoopSessionIntelModel.sparkline(Arrays.asList(7, 7, 7)));
    }

    // ---- history stats ---------------------------------------------------------------------------

    @Test
    void statsOfAnEmptyRingReportsNothingMeasured() {
        CoopSessionIntelModel.HistoryStats stats = CoopSessionIntelModel.empty().stats();

        assertEquals(0, stats.samples());
        assertNull(stats.minRttMillis());
        assertNull(stats.medianRttMillis());
        assertNull(stats.maxRttMillis());
        assertEquals(-1, stats.medianLossPercent());
    }

    @Test
    void statsIgnoreUnmeasuredSamplesButStillCountThem() {
        List<CoopSessionIntelModel.HistoryPoint> points = List.of(
                new CoopSessionIntelModel.HistoryPoint(30, 0),
                new CoopSessionIntelModel.HistoryPoint(null, -1),
                new CoopSessionIntelModel.HistoryPoint(10, 5),
                new CoopSessionIntelModel.HistoryPoint(50, 20));

        CoopSessionIntelModel.HistoryStats stats = CoopSessionIntelModel.statsOf(points);

        assertEquals(4, stats.samples());
        assertEquals(10, stats.minRttMillis());
        assertEquals(30, stats.medianRttMillis());
        assertEquals(50, stats.maxRttMillis());
        assertEquals(0, stats.minLossPercent());
        assertEquals(5, stats.medianLossPercent());
        assertEquals(20, stats.maxLossPercent());
    }

    @Test
    void historyColumnsPreserveOrderAndTurnUnmeasuredLossIntoGaps() {
        CoopSessionIntelModel model = new CoopSessionIntelModel(CoopConnectionRole.HOST, "s", "p",
                null, null, null,
                List.of(new CoopSessionIntelModel.HistoryPoint(10, 1),
                        new CoopSessionIntelModel.HistoryPoint(null, -1)),
                null, List.of());

        assertEquals(Arrays.asList(10, null), model.rttHistory());
        assertEquals(Arrays.asList(1, null), model.lossHistory());
    }

    // ---- reachability wording --------------------------------------------------------------------

    @Test
    void reachabilityTierWording() {
        assertEquals("已通过 UPNP 映射端口",
                CoopSessionIntelModel.reachabilityTierText("UPNP", true, true, false, ""));
        assertEquals("已通过 NAT_PMP 映射端口，但运营商级 NAT 会导致该端口无法从外部访问",
                CoopSessionIntelModel.reachabilityTierText("NAT_PMP", true, true, true, ""));
        assertEquals("正在与路由器协商端口映射",
                CoopSessionIntelModel.reachabilityTierText("NONE", false, false, false, ""));
        assertEquals("未映射（尚未尝试）",
                CoopSessionIntelModel.reachabilityTierText(null, false, true, false, "  "));
        assertEquals("未映射（no UPnP gateway answered）",
                CoopSessionIntelModel.reachabilityTierText("NONE", false, true, false,
                        "no UPnP gateway answered"));
    }

    @Test
    void reachabilityEndpointWording() {
        assertEquals("1.2.3.4:7777", CoopSessionIntelModel.reachabilityEndpointText("1.2.3.4:7777"));
        assertEquals("尚未检测到", CoopSessionIntelModel.reachabilityEndpointText(""));
        assertEquals("尚未检测到", CoopSessionIntelModel.reachabilityEndpointText(null));
    }

    @Test
    void cgnatWording() {
        assertEquals("是——100.72.1.9属于私有地址，IPv4 端口转发无法让外网连接到你",
                CoopSessionIntelModel.cgnatText(true, "100.72.1.9"));
        assertEquals("是——路由器的外部地址属于私有地址，IPv4 端口转发无法让外网连接到你",
                CoopSessionIntelModel.cgnatText(true, null));
        assertEquals("否——84.10.2.3是公网地址",
                CoopSessionIntelModel.cgnatText(false, " 84.10.2.3 "));
        assertEquals("未知（尚未检测到外部地址）",
                CoopSessionIntelModel.cgnatText(false, ""));
    }

    @Test
    void reachabilityRecordNeverHoldsNulls() {
        CoopSessionIntelModel.Reachability reach =
                new CoopSessionIntelModel.Reachability(null, null, null);

        assertEquals("", reach.tierText());
        assertEquals("", reach.externalEndpoint());
        assertEquals("", reach.cgnatVerdict());
    }

    // ---- list row --------------------------------------------------------------------------------

    @Test
    void listLineFallsBackToTheStateWhenThereIsNoRtt() {
        assertEquals("未开始联机", CoopSessionIntelModel.listLine(null));
        assertEquals("未开始联机", CoopSessionIntelModel.listLine(CoopSessionIntelModel.empty()));
        assertEquals("等待加入者", CoopSessionIntelModel.listLine(
                new CoopSessionIntelModel(CoopConnectionRole.HOST, "等待加入者", "", null,
                        null, null, List.of(), null, List.of())));
    }

    @Test
    void listLineShowsRttAndFlagsTheFallback() {
        CoopSessionIntelModel udp = new CoopSessionIntelModel(CoopConnectionRole.HOST,
                "联机中", "Ayo", sample(42, 0, CoopSessionIntelModel.TRANSPORT_UDP),
                null, null, List.of(), null, List.of());
        CoopSessionIntelModel tcp = new CoopSessionIntelModel(CoopConnectionRole.HOST,
                "联机中", "Ayo",
                sample(180, 0, CoopSessionIntelModel.TRANSPORT_TCP_FALLBACK),
                null, null, List.of(), null, List.of());

        assertEquals("联机中 · 42 毫秒", CoopSessionIntelModel.listLine(udp));
        assertEquals("联机中 · 180 毫秒（TCP 回退）", CoopSessionIntelModel.listLine(tcp));
    }
}
