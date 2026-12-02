package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.colony.CoopColonyIncome;
import coop.colony.CoopExpeditionWarning;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

class CoopCampaignColonySession307Test {
    private static CampaignUIAPI ui(Consumer<String> sink) {
        return (CampaignUIAPI) Proxy.newProxyInstance(CampaignUIAPI.class.getClassLoader(), new Class[]{CampaignUIAPI.class},
                (p, method, args) -> {
                    if (method.getName().equals("addMessage")) sink.accept((String) args[0]);
                    return defaultValue(method.getReturnType());
                });
    }

    @TestFactory List<DynamicTest> incomeComparisonPairsEitherArrivalOrderOnceWithoutReadingWorldOrMovingCredits() {
        var cases = new ArrayList<DynamicTest>();
        for (boolean localFirst : new boolean[]{true, false}) cases.add(DynamicTest.dynamicTest("localFirst=" + localFirst, () -> {
            SectorAPI old = Global.getSector();
            try {
                Global.setSector((SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class[]{SectorAPI.class},
                        (p, method, args) -> { throw new AssertionError("drift comparison must not access campaign/credits: " + method.getName()); }));
                var lines = new ArrayList<String>(); var state = new CoopCampaignColonySession(8, lines::add);
                var totals = new CoopColonyIncome.MonthTotals(100, 20, 1);
                if (localFirst) state.localIncome(totals);
                else { state.hostIncomeNet(85); state.hostIncomeCount(2); }
                state.logIncomeDriftIfReady(); assertTrue(lines.isEmpty());
                if (localFirst) { state.hostIncomeNet(85); state.hostIncomeCount(2); }
                else state.localIncome(totals);
                state.logIncomeDriftIfReady(); state.logIncomeDriftIfReady();
                assertEquals(List.of(CoopColonyIncome.driftLine(totals, 85, 2)), lines);
                state.localIncome(totals); state.logIncomeDriftIfReady(); assertEquals(1, lines.size());
                state.hostIncomeNet(80); state.hostIncomeCount(1); state.logIncomeDriftIfReady();
                assertEquals(2, lines.size());
            } finally { Global.setSector(old); }
        }));
        return cases;
    }

    @Test void failedDriftLoggingRetainsBothHalvesUntilARealSuccessfulEmission() {
        var fail = new AtomicBoolean(true); var lines = new ArrayList<String>();
        var state = new CoopCampaignColonySession(8, text -> {
            if (fail.get()) throw new IllegalStateException("injected logger failure");
            lines.add(text);
        });
        state.localIncome(new CoopColonyIncome.MonthTotals(10, 2, 1)); state.hostIncomeNet(8); state.hostIncomeCount(1);
        assertThrows(IllegalStateException.class, state::logIncomeDriftIfReady);
        fail.set(false); state.logIncomeDriftIfReady(); state.logIncomeDriftIfReady();
        assertEquals(1, lines.size());
    }

    @Test void bannersKeepNewestEightAndRemainQueuedWithoutUi() {
        var state = new CoopCampaignColonySession(8, text -> {}); var shown = new ArrayList<String>();
        state.queueIncomeBanner(null); state.queueIncomeBanner("");
        for (int n = 0; n < 10; n++) state.queueIncomeBanner("banner" + n);
        assertEquals(8, state.pendingIncomeBannerCount());
        state.flushIncomeBanners(() -> null); assertEquals(8, state.pendingIncomeBannerCount());
        state.flushIncomeBanners(() -> ui(shown::add));
        assertEquals(List.of("banner2", "banner3", "banner4", "banner5", "banner6", "banner7", "banner8", "banner9"), shown);
        assertEquals(0, state.pendingIncomeBannerCount());
    }

    @Test void failedUiLookupRetainsTheWholeQueueForTheNextFrame() {
        var state = new CoopCampaignColonySession(8, text -> {}); var shown = new ArrayList<String>();
        state.queueIncomeBanner("later");
        assertDoesNotThrow(() -> state.flushIncomeBanners(() -> { throw new IllegalStateException("UI unavailable"); }));
        assertEquals(1, state.pendingIncomeBannerCount());
        state.flushIncomeBanners(() -> ui(shown::add)); assertEquals(List.of("later"), shown);
    }

    @Test void failedIndividualBannerIsConsumedWhileTheRemainingQueueContinues() {
        var state = new CoopCampaignColonySession(8, text -> {}); var shown = new ArrayList<String>();
        state.queueIncomeBanner("bad"); state.queueIncomeBanner("good");
        state.flushIncomeBanners(() -> ui(text -> {
            if (text.equals("bad")) throw new IllegalStateException("injected display failure");
            shown.add(text);
        }));
        assertEquals(List.of("good"), shown); assertEquals(0, state.pendingIncomeBannerCount());
    }

    @Test void emptyBannerQueueDoesNotQuerySectorOrUi() {
        new CoopCampaignColonySession(8, text -> {}).flushIncomeBanners(() -> {
            throw new AssertionError("empty queue must not query UI");
        });
    }

    @Test void managementApplyAndStableDomainObjectsRemainReusableAcrossReset() {
        var state = new CoopCampaignColonySession(8, text -> {});
        var ledger = state.managementLedger(); var diff = state.managementDiff(); var poll = state.managementPoll();
        state.managementApply(s -> false); assertFalse(state.applyManagement(null));
        state.managementApply(s -> true);
        assertFalse(state.managementPollDue(1999, 2000)); assertTrue(state.managementPollDue(2000, 2000));
        assertFalse(state.managementPollDue(3000, 2000));
        state.resetManagementForTeardown(); state.resetManagementForRegistration();
        assertTrue(state.applyManagement(null), "the configured apply seam is not silently reverted");
        assertTrue(state.managementPollDue(2000, 2000));
        assertSame(ledger, state.managementLedger()); assertSame(diff, state.managementDiff()); assertSame(poll, state.managementPoll());
    }

    @Test void warningRearmRetainsReceivedSetAndTeardownExplicitlyClearsIt() {
        var state = new CoopCampaignColonySession(8, text -> {});
        var warnings = List.of(new CoopExpeditionWarning(CoopExpeditionWarning.Kind.RAID, "pirates", "market", "Market", 3,
                CoopExpeditionWarning.Status.INBOUND, "raid"));
        state.acceptWarnings(warnings);
        assertTrue(state.warningHostPollDue(100, 5000)); assertFalse(state.warningHostPollDue(5099, 5000));
        assertTrue(state.warningHashChanged("hash")); assertFalse(state.warningHashChanged("hash"));
        assertTrue(state.warningReconcileDue(100, 2000)); assertFalse(state.warningReconcileDue(2099, 2000));
        state.resetWarningStreams();
        assertTrue(state.warningsReceived()); assertSame(warnings, state.warnings());
        assertTrue(state.warningHostPollDue(100, 5000)); assertTrue(state.warningHashChanged("hash"));
        assertTrue(state.warningReconcileDue(100, 2000));
        state.clearDesiredWarnings(); assertFalse(state.warningsReceived()); assertTrue(state.warnings().isEmpty());
    }

    @Test void blockedStorageAndIncomeStateResetAreReusableWithoutCreatingRecovery() {
        var lines = new ArrayList<String>(); var state = new CoopCampaignColonySession(8, lines::add);
        var market = new CoopCampaignMarketSession<String>(id -> id, 16, 16);
        market.blockStorage("old", 0); assertEquals(1, market.blockedStorageCount());
        market.markStorageRequested(); assertTrue(market.blockedStorageRequested());
        market.clearBlockedStorage(); assertNull(market.blockedStorageMarket()); assertEquals(0, market.blockedStorageCount());
        assertFalse(market.blockedStorageRequested());
        assertNull(state.recovery()); state.closeExistingRecovery(); assertNull(state.recovery());
        state.localIncome(new CoopColonyIncome.MonthTotals(10, 2, 1)); state.queueIncomeBanner("old");
        state.clearIncomeState(); state.hostIncomeNet(8); state.hostIncomeCount(1); state.logIncomeDriftIfReady();
        assertTrue(lines.isEmpty()); assertEquals(0, state.pendingIncomeBannerCount());
        state.localIncome(new CoopColonyIncome.MonthTotals(10, 2, 1)); state.logIncomeDriftIfReady(); assertEquals(1, lines.size());
        market.blockStorage("new", 2); assertEquals("new", market.blockedStorageMarket()); assertFalse(market.blockedStorageRequested());
    }

    @Test void disposingAnUnstartedReplicatorDoesNotConstructOrSendRecoveryTraffic() {
        var port = (CoopMessageTransport) Proxy.newProxyInstance(CoopMessageTransport.class.getClassLoader(), new Class[]{CoopMessageTransport.class},
                (p, method, args) -> {
                    if (method.getName().equals("setOutboundDiscardListener")) return null;
                    throw new AssertionError("teardown must not query or send lazy recovery traffic: " + method.getName());
                });
        var replicator = new CoopCampaignReplicator(port, new CoopSessionState(), () -> 0L);
        assertDoesNotThrow(() -> replicator.dispose(null));
        assertDoesNotThrow(() -> replicator.dispose(null));
    }

    @Test void invalidBannerBoundsAreRejectedBeforeAnyQueueOperation() {
        assertThrows(IllegalArgumentException.class, () -> new CoopCampaignColonySession(0));
        assertThrows(IllegalArgumentException.class, () -> new CoopCampaignColonySession(-1));
    }
}
