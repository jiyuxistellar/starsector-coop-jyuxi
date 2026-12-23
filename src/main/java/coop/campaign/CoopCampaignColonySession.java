package coop.campaign;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import coop.colony.CoopColonyIncome;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.colony.CoopExpeditionWarning;
import coop.util.CoopLog;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Colony session state, staged cleanup, drift pairing and deferred UI; native capture adapters are reused. */
final class CoopCampaignColonySession {
    private final CoopColonySync.Ledger lifecycleLedger = new CoopColonySync.Ledger();
    private CoopColonySync.ColonizationCapture lifecycleCapture;
    private CoopColonyRecovery recovery;
    private final CoopColonyManagement.Ledger managementLedger = new CoopColonyManagement.Ledger();
    private final CoopColonyManagement.Diff managementDiff = new CoopColonyManagement.Diff();
    private final CoopColonyManagement.Poll managementPoll = new CoopColonyManagement.Poll();
    private final Map<String, Long> managementSequence = new HashMap<>();
    record ManagementEdit(CoopColonyManagement.Edit edit, String planet, String faction, long revision) {
        Map<String, Object> save() {
            return new LinkedHashMap<>(Map.of("baseline", edit.before().encode(), "mgmt", edit.after().encode(),
                    "planet", planet, "faction", faction, "colonyRevision", revision));
        }

        static ManagementEdit read(Object saved) {
            if (!(saved instanceof Map<?, ?> fields)) throw new IllegalArgumentException("invalid saved colony edit");
            var before = CoopColonyManagement.decode((String) fields.get("baseline"));
            var after = CoopColonyManagement.decode((String) fields.get("mgmt"));
            return new ManagementEdit(new CoopColonyManagement.Edit(before, after), (String) fields.get("planet"),
                    (String) fields.get("faction"), ((Number) fields.get("colonyRevision")).longValue());
        }
    }
    private Predicate<CoopColonyManagement.State> managementApply = CoopColonyManagement::applyToEngine;
    private long lastManagementPollMillis;
    private CoopColonyIncome.MonthEndCapture incomeCapture;
    private final Deque<String> incomeBanners = new ArrayDeque<>();
    private final int maximumIncomeBanners;
    private final Consumer<String> driftLog;
    private Float hostColonyNet;
    private long hostColonyCount;
    private CoopColonyIncome.MonthTotals localColonyTotals;
    private long nextWarningPollMillis;
    private String warningSetHash = "";
    private List<CoopExpeditionWarning> desiredWarnings = List.of();
    private boolean desiredWarningsReceived;
    private long nextWarningReconcileMillis;

    CoopCampaignColonySession(int maximumIncomeBanners) {
        this(maximumIncomeBanners, text -> CoopLog.info(CoopCampaignColonySession.class, text));
    }
    CoopCampaignColonySession(int maximumIncomeBanners, Consumer<String> driftLog) {
        if (maximumIncomeBanners < 1) throw new IllegalArgumentException("Nonpositive income banner bound");
        this.maximumIncomeBanners = maximumIncomeBanners;
        this.driftLog = Objects.requireNonNull(driftLog);
    }

    CoopColonySync.Ledger lifecycleLedger() { return lifecycleLedger; }
    CoopColonySync.ColonizationCapture lifecycleCapture() { return lifecycleCapture; }
    void lifecycleCapture(CoopColonySync.ColonizationCapture capture) { lifecycleCapture = capture; }
    CoopColonyIncome.MonthEndCapture incomeCapture() { return incomeCapture; }
    void incomeCapture(CoopColonyIncome.MonthEndCapture capture) { incomeCapture = capture; }
    CoopColonyRecovery recovery() { return recovery; }
    void recovery(CoopColonyRecovery runtime) { recovery = runtime; }
    CoopColonyManagement.Ledger managementLedger() { return managementLedger; }
    CoopColonyManagement.Diff managementDiff() { return managementDiff; }
    CoopColonyManagement.Poll managementPoll() { return managementPoll; }
    void managementApply(Predicate<CoopColonyManagement.State> apply) { managementApply = Objects.requireNonNull(apply, "apply"); }
    boolean applyManagement(CoopColonyManagement.State state) { return managementApply.test(state); }

    static CoopColonyManagement.State overlayManagementEdits(Map<String, Object> pending, CoopColonyManagement.State committed,
                                                              String planet, String faction, long revision) {
        for (var stored : pending.values()) {
            var edit = ManagementEdit.read(stored);
            if (edit.planet().equals(planet) && edit.faction().equals(faction) && edit.revision() == revision
                    && edit.edit().after().marketId().equals(committed.marketId())) {
                committed = edit.edit().mergeOnto(committed);
            }
        }
        return committed;
    }

    boolean acceptsBuildProgress(String market, long sequence) {
        if (sequence <= managementSequence.getOrDefault(market, -1L)) return false;
        managementSequence.put(market, sequence);
        return true;
    }

    boolean managementPollDue(long nowMillis, long intervalMillis) {
        if (nowMillis - lastManagementPollMillis < intervalMillis) return false;
        lastManagementPollMillis = nowMillis;
        return true;
    }
    void resetManagementForRegistration() {
        managementDiff.reset(); managementPoll.armBaseline(); managementSequence.clear(); lastManagementPollMillis = 0;
    }
    void resetManagementForTeardown() {
        managementDiff.reset(); managementPoll.reset(); managementSequence.clear();
        lastManagementPollMillis = 0; managementLedger.clear();
    }

    /** A teardown must never create the lazy native recovery merely in order to close it. */
    void closeExistingRecovery() {
        if (recovery != null) { recovery.close(); recovery = null; }
    }
    void clearIncomeCapture() {
        if (incomeCapture != null) incomeCapture.reset();
        incomeCapture = null;
    }
    void clearLifecycleState() {
        if (lifecycleCapture != null) lifecycleCapture.reset();
        lifecycleCapture = null;
        lifecycleLedger.clear();
    }

    void localIncome(CoopColonyIncome.MonthTotals totals) { localColonyTotals = totals; }
    void hostIncomeNet(float net) { hostColonyNet = net; }
    void hostIncomeCount(long count) { hostColonyCount = count; }

    /** Emits a comparison once both halves arrive. It never moves credits or applies remote totals. */
    void logIncomeDriftIfReady() {
        if (hostColonyNet == null || localColonyTotals == null) return;
        driftLog.accept(CoopColonyIncome.driftLine(localColonyTotals, hostColonyNet, hostColonyCount));
        hostColonyNet = null; hostColonyCount = 0; localColonyTotals = null;
    }

    void queueIncomeBanner(String text) {
        if (text == null || text.isEmpty()) return;
        while (incomeBanners.size() >= maximumIncomeBanners) incomeBanners.poll();
        incomeBanners.add(text);
    }
    int pendingIncomeBannerCount() { return incomeBanners.size(); }

    void flushIncomeBanners(Supplier<CampaignUIAPI> uiLookup) {
        if (incomeBanners.isEmpty()) return;
        try {
            CampaignUIAPI ui = uiLookup.get();
            if (ui == null) return;
            String banner;
            while ((banner = incomeBanners.poll()) != null) {
                try { ui.addMessage(banner); }
                catch (RuntimeException | LinkageError ignored) {
                    // Best-effort display only; the month-end split has already happened.
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignColonySession.class, "Failed to post a coop colony income banner", ex);
        }
    }

    void clearIncomeState() {
        incomeBanners.clear(); hostColonyNet = null; hostColonyCount = 0; localColonyTotals = null;
    }

    boolean warningHostPollDue(long nowMillis, long intervalMillis) {
        if (nowMillis < nextWarningPollMillis) return false;
        nextWarningPollMillis = nowMillis + intervalMillis;
        return true;
    }
    boolean warningHashChanged(String hash) {
        if (hash.equals(warningSetHash)) return false;
        warningSetHash = hash;
        return true;
    }
    boolean warningsReceived() { return desiredWarningsReceived; }
    List<CoopExpeditionWarning> warnings() { return desiredWarnings; }
    void acceptWarnings(List<CoopExpeditionWarning> warnings) {
        desiredWarnings = warnings; desiredWarningsReceived = true; nextWarningReconcileMillis = 0;
    }
    boolean warningReconcileDue(long nowMillis, long intervalMillis) {
        if (nowMillis < nextWarningReconcileMillis) return false;
        nextWarningReconcileMillis = nowMillis + intervalMillis;
        return true;
    }
    void resetWarningStreams() { nextWarningPollMillis = 0; nextWarningReconcileMillis = 0; warningSetHash = ""; }
    void clearDesiredWarnings() { desiredWarnings = List.of(); desiredWarningsReceived = false; }
}
