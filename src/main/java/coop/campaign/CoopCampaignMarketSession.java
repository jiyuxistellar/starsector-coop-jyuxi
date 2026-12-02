package coop.campaign;

import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * One campaign session's market/warehouse replication state and deferred traffic.
 * Teardown operations are separate because their position relative to native UI restoration,
 * listener removal and mapping release is part of the existing protocol. They remain reusable.
 * The payload type preserves the caller's existing private capture DTO without a reverse dependency.
 */
final class CoopCampaignMarketSession<T> implements CoopMarketPeople.Baselines {
    private final CoopMarketSync sync = new CoopMarketSync();
    private final CoopMarketIds ids = new CoopMarketIds();
    private final CoopMarketSyncGate gate = new CoopMarketSyncGate();
    private final CoopMarketRestockDeferral restock = new CoopMarketRestockDeferral();
    private final CoopStorageUnlockSync unlock = new CoopStorageUnlockSync(CoopStorageUnlockSync.liveEngine());
    private final CoopCommissionSync commission = new CoopCommissionSync(CoopCommissionSync.liveEngine());
    private final Map<String, Map<String, CoopMarketSync.ItemKind>> hireBaselines = new HashMap<>();
    private final Set<String> appliedTransactions = new LinkedHashSet<>();
    private final List<T> heldTransactions = new ArrayList<>();
    private final Set<String> pendingUnlocks = new LinkedHashSet<>();
    private final Function<T, String> payloadMarketId;
    private final int maximumHeldTransactions;
    private final int maximumAppliedTransactions;
    private String blockedStorageMarket;
    private int blockedStorageCount;
    private boolean blockedStorageRequested;
    private String openRequestedFor;
    private String isolatedStorageForDock;

    CoopCampaignMarketSession(Function<T, String> payloadMarketId,
                              int maximumHeldTransactions, int maximumAppliedTransactions) {
        this.payloadMarketId = payloadMarketId;
        this.maximumHeldTransactions = maximumHeldTransactions;
        this.maximumAppliedTransactions = maximumAppliedTransactions;
    }

    CoopMarketSync sync() { return sync; }
    CoopMarketIds ids() { return ids; }
    CoopMarketSyncGate gate() { return gate; }
    CoopMarketRestockDeferral restock() { return restock; }
    CoopStorageUnlockSync unlock() { return unlock; }
    CoopCommissionSync commission() { return commission; }
    String openRequestedFor() { return openRequestedFor; }
    void openedFor(String marketId) {
        if (!Objects.equals(openRequestedFor, marketId)) isolatedStorageForDock = null;
        openRequestedFor = marketId;
    }
    void closeDock() { openRequestedFor = null; isolatedStorageForDock = null; }
    boolean storageIsolatedDuringDock(String marketId) { return isolatedStorageForDock != null && isolatedStorageForDock.equals(marketId); }
    void isolateStorageForDock(String marketId) { isolatedStorageForDock = marketId; }

    public boolean hasHireBaseline(String marketId) { return hireBaselines.containsKey(marketId); }
    public Map<String, CoopMarketSync.ItemKind> hireBaseline(String marketId) { return hireBaselines.get(marketId); }
    public void putHireBaseline(String marketId, Map<String, CoopMarketSync.ItemKind> baseline) { hireBaselines.put(marketId, baseline); }
    public void forgetHireBaseline(String marketId) { hireBaselines.remove(marketId); }

    boolean recordApplied(String senderId, long sequence) {
        String key = (senderId == null ? "" : senderId) + "#" + sequence;
        if (!appliedTransactions.add(key)) return false;
        while (appliedTransactions.size() > maximumAppliedTransactions) {
            appliedTransactions.remove(appliedTransactions.iterator().next());
        }
        return true;
    }

    void hold(T transaction) {
        if (heldTransactions.size() >= maximumHeldTransactions) {
            CoopLog.warn(CoopCampaignMarketSession.class, "Coop MARKET_TXN DROPPED: the hold queue for"
                    + " unpaired hidden bases is full (" + maximumHeldTransactions + "); the partner"
                    + " will not see " + transaction);
            return;
        }
        heldTransactions.add(transaction);
        CoopLog.info(CoopCampaignMarketSession.class, "Coop MARKET_TXN held until the base is paired: "
                + transaction + " (held=" + heldTransactions.size() + ")");
    }

    /** Remove the whole matching batch before a caller sends it; sending may hold traffic again. */
    List<T> takeHeldFor(String localMarketId, String previousLocalMarketId) {
        List<T> ready = new ArrayList<>();
        if (heldTransactions.isEmpty() || localMarketId == null) return ready;
        for (Iterator<T> it = heldTransactions.iterator(); it.hasNext();) {
            T held = it.next();
            String id = payloadMarketId.apply(held);
            if (localMarketId.equals(id) || previousLocalMarketId != null && previousLocalMarketId.equals(id)) {
                it.remove();
                ready.add(held);
            }
        }
        if (!ready.isEmpty()) {
            CoopLog.info(CoopCampaignMarketSession.class, "Coop flushing held MARKET_TXNs market="
                    + localMarketId + " count=" + ready.size());
        }
        return ready;
    }

    void noteUnlock(String marketId) { pendingUnlocks.add(marketId); }

    /** Preserve remove-before-send and per-entry failure boundaries of the original iterator. */
    void flushUnlocks(Predicate<String> mustWait, Consumer<String> report) {
        for (Iterator<String> it = pendingUnlocks.iterator(); it.hasNext();) {
            String unlocked = it.next();
            if (mustWait.test(unlocked)) continue;
            it.remove();
            report.accept(unlocked);
        }
    }

    void reportAndClearUnflushed() {
        if (!heldTransactions.isEmpty()) {
            CoopLog.warn(CoopCampaignMarketSession.class, "Coop session ended with " + heldTransactions.size()
                    + " MARKET_TXN(s) still held for unpaired hidden bases; the partner never saw: "
                    + heldTransactions);
            heldTransactions.clear();
        }
        if (!pendingUnlocks.isEmpty()) {
            CoopLog.warn(CoopCampaignMarketSession.class, "Coop session ended with " + pendingUnlocks.size()
                    + " storage unlock(s) still unreported for unpaired hidden bases; the partner's locker stays shut at: "
                    + pendingUnlocks);
            pendingUnlocks.clear();
        }
    }

    String blockedStorageMarket() { return blockedStorageMarket; }
    int blockedStorageCount() { return blockedStorageCount; }
    boolean blockedStorageRequested() { return blockedStorageRequested; }
    void markStorageRequested() { blockedStorageRequested = true; }
    void blockStorage(String marketId, int snapshotCount) {
        if (marketId.equals(blockedStorageMarket)) {
            blockedStorageCount = Math.max(blockedStorageCount, snapshotCount);
            return;
        }
        blockedStorageMarket = marketId; blockedStorageCount = Math.max(1, snapshotCount); blockedStorageRequested = false;
    }
    void clearBlockedStorage() {
        blockedStorageMarket = null; blockedStorageCount = 0; blockedStorageRequested = false;
    }

    void releaseRestockHolds() { restock.releaseExcept(Set.of()); }
    void rearmStorageUnlock() { unlock.reset(); }
    void rearmCommission() { commission.reset(); }
    void clearMappings() { ids.clear(); }
    void clearCommissionMirror() { commission.clearMirrored(); commission.reset(); }

    void resetMarketState() {
        sync.clear();
        hireBaselines.clear();
        closeDock();
        appliedTransactions.clear();
    }

    void releaseGateForTeardown(Runnable restoreNativeOptions) {
        if (gate.pendingMarketId() != null) {
            restoreNativeOptions.run();
            gate.clear();
        }
    }
}
