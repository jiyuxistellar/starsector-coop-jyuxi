package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import coop.ui.CoopFeed;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** One campaign market flow: claims, gate, canonical snapshots, reliable deltas, hire claims and reusable cleanup. */
final class CoopCampaignMarketRuntime {
    interface CampaignPort extends CoopMarketReplay {
        boolean active();
        void baselineColonyManagement(MarketAPI market);
        void reportColonyManagement(MarketAPI market);
        boolean blocksStorage(String marketId);
        boolean storageAuthorityConflicts(String marketId);
        void trade(String playerId, String marketId, long credits);
        boolean emitWorldDelta(CoopWorldDelta.Kind kind, String entityId, String payload);
        void emitWorldDeltaBaseline(CoopWorldDelta.Kind kind, String entityId, String payload);
    }
    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final coop.net.CoopReliableTextParts stockParts = new coop.net.CoopReliableTextParts();
    private final coop.net.CoopReliableTextParts transactionParts = new coop.net.CoopReliableTextParts();
    private final CampaignPort campaign;
    private final Class<?> logSource;
    private final CoopCampaignMarketSession<HeldMarketTxn> marketSession =
            new CoopCampaignMarketSession<>(HeldMarketTxn::marketId, MAX_HELD_MARKET_TXNS, MARKET_TXN_LEDGER_MAX);
    private final CoopMarketInventory inventory;
    private final CoopMarketPeople people;
    private final CoopMarketTransactionReceiver transactions;
    private final CoopCommodityCheckout commodityCheckout;
    private final CoopMarketOfficerCheckout officerCheckout;
    private final CoopStoredShipDetails hulls;
    private java.util.function.BiConsumer<String, String> marketCloseObserver;
    private static final List<String> SHARED_SUBMARKETS = CoopMarketInventory.SHARED_SUBMARKETS;

    CoopCampaignMarketRuntime(CoopMessageTransport service, CoopSessionState session, LongSupplier clock,
            CampaignPort campaign, CoopStoredShipDetails hulls, Class<?> logSource) {
        this.service = service; this.session = session; this.clock = clock;
        this.campaign = campaign; this.logSource = logSource; this.hulls = hulls;
        this.inventory = new CoopMarketInventory(session, marketSession.ids(), campaign, this::isGuest, hulls, logSource);
        this.commodityCheckout = new CoopCommodityCheckout(service,session,clock,campaign,marketSession,inventory,hulls);
        this.people = new CoopMarketPeople(marketSession, campaign, logSource);
        this.officerCheckout = new CoopMarketOfficerCheckout(service,session,clock,campaign,marketSession,people);
        this.transactions = new CoopMarketTransactionReceiver(service, session, clock, campaign, marketSession,
                inventory, people, hulls, this::storageSyncBlocked, logSource);
    }
    void bindMappings() { marketSession.ids().setListener(this::onMarketIdMapped); }
    CoopMarketInventory inventory() { return inventory; }
    CoopMarketIds ids() { return marketSession.ids(); }
    CoopMarketSync sync() { return marketSession.sync(); }
    CoopMarketSyncGate gate() { return marketSession.gate(); }
    boolean storageIsolatedDuringDock(String market) {
        return marketSession.storageIsolatedDuringDock(market) || market.equals(marketSession.openRequestedFor())
                && campaign.storageAuthorityConflicts(market);
    }
    void setMarketCloseObserver(java.util.function.BiConsumer<String, String> observer) { marketCloseObserver = observer; }
    void putHireBaseline(String id, Map<String, CoopMarketSync.ItemKind> baseline) { marketSession.putHireBaseline(id, baseline); }
    Map<String, CoopMarketSync.ItemKind> hireBaseline(String id) { return marketSession.hireBaseline(id); }
    void applyRemoteStorage(String id) {
        String market = marketSession.ids().toLocal(id);
        if (!marketSession.storageIsolatedDuringDock(market) && !campaign.storageAuthorityConflicts(market)) {
            marketSession.unlock().applyRemote(market);
        }
    }
    void applyRemoteCommission(String state) { marketSession.commission().applyRemote(state); }
    void clearBlockedStorage() { marketSession.clearBlockedStorage(); }
    void releaseRestockHolds() { marketSession.releaseRestockHolds(); }
    void rearmStorageUnlock() { marketSession.rearmStorageUnlock(); }
    void rearmCommission() { marketSession.rearmCommission(); }
    void reportAndClearUnflushed() { marketSession.reportAndClearUnflushed(); }
    void clearMappings() { marketSession.clearMappings(); }
    void clearCommissionMirror() { marketSession.clearCommissionMirror(); }
    void resetMarketState() { marketSession.resetMarketState(); stockParts.clear(); transactionParts.clear(); }
    void releaseGateForTeardown() { marketSession.releaseGateForTeardown(() -> releaseMarketSyncGate("session teardown")); }
    void onColonyStateCommitted(String market) {
        if (!isGuest() || !market.equals(marketSession.blockedStorageMarket())
                || marketSession.blockedStorageRequested()) return;
        marketSession.markStorageRequested();
        if (!marketSession.storageIsolatedDuringDock(market)
                && market.equals(marketSession.gate().pendingMarketId()) && marketSession.gate().isBlocking(now())) {
            send(CoopMessages.marketOpen(session.sessionId(), service.nextSeq(), now(),
                    marketSession.ids().toWire(market), Submarkets.SUBMARKET_STORAGE, session.localPlayerId()));
        } else if (market.equals(marketSession.openRequestedFor())) {
            var sector = Global.getSector();
            var ui = sector == null ? null : sector.getCampaignUI();
            if (ui != null) ui.addMessage("殖民地已确认；请离开后重新停靠，以重新核对仓储库存。");
        }
    }
    private void send(CoopMessages.Message message) { service.send(message); }
    private void sendTo(String sender, CoopMessages.Message message) { service.sendTo(sender, message); }
    private long now() { return clock.getAsLong(); }
    private boolean isHost() { return service.role() == CoopConnectionRole.HOST; }
    private boolean isGuest() { return service.role() == CoopConnectionRole.GUEST; }
    private boolean isActive() { return campaign.active(); }

    /** How many {@code (senderId, seq)} pairs the duplicate-transaction ledger remembers. */
    private static final int MARKET_TXN_LEDGER_MAX = 512;
    /**
     * Bound on the above. The window is one {@code BASE_SET} wide, so a handful is the realistic
     * worst case; the cap only exists so a mapping that never lands cannot grow this without limit.
     */
    static final int SNAPSHOT_WARN_BYTES = 768 * 1024;
    static final int SNAPSHOT_MAX_BYTES = 1024 * 1024;
    static final int MAX_HELD_MARKET_TXNS = 256;
    /**
     * Per-frame (guest): hold the dock dialog's trade options shut while a {@code MARKET_SNAPSHOT} is
     * outstanding, so nothing can be bought against the guest's own un-synced roll and no snapshot can
     * land under an open trade screen. See {@link CoopMarketSyncGate} for why both are real defects at
     * WAN latency and why the gate must always time out.
     *
     * <p>The disable is re-asserted every frame rather than once, because the rule engine repopulates
     * the option panel on its own schedule (any {@code FireBest}/{@code MarketPostOpen} pass rebuilds
     * it) and a one-shot disable would silently come back enabled.
     */
    private java.util.function.Predicate<MarketAPI> marketAccessCheck = market -> true;
    private boolean marketAccessHeld;
    private boolean enforceMarketAccess;

    /** One held {@code MARKET_TXN}, in the local ids its caller passed. */
    private record HeldMarketTxn(String marketId, String submarketId, CoopMarketSync.ItemKind kind,
                                 String itemId, int qty, String detail) {
        @Override
        public String toString() {
            return kind + ":" + itemId + " qty=" + qty + " market=" + marketId
                    + " submarket=" + submarketId;
        }
    }

    void beforeMarketRestockSave() { marketSession.restock().beforeSave(); }

    void afterMarketRestockSave() { marketSession.restock().afterSave(); }

    /** Called on the campaign thread after interaction claims are updated. No wall-clock refill. */
    void syncTradingMarkets(java.util.Set<String> activeMarkets) {
        for (String id : marketSession.restock().releaseExcept(activeMarkets)) {
            MarketAPI market = inventory.findMarket(id);
            if (isHost() && isActive() && market != null && service.isConnected()) {
                // Transactions arrive before RELEASE on the same ordered stream. Stock only after
                // the native elapsed timers are restored, then send the resulting canonical shelf.
                broadcastMarketSnapshot(market);
            }
        }
        for (String id : activeMarkets) {
            if (marketSession.restock().pinHeld(id)) continue;
            MarketAPI market = inventory.findMarket(id);
            if (market == null) continue;
            var plugins = new java.util.ArrayList<com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin>();
            var submarkets = market.getSubmarketsCopy();
            if (submarkets == null) continue;
            for (var sub : submarkets) {
                if (!inventory.isSharedSubmarket(sub.getSpecId()) || Submarkets.SUBMARKET_STORAGE.equals(sub.getSpecId())) continue;
                if (sub.getPlugin() instanceof com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin base) {
                    // Native stock is lazy. Generate it before zeroing a first-dock timer.
                    if (!marketSession.restock().isHeld(id)) inventory.ensureSubmarketStocked(market, sub.getSpecId());
                    plugins.add(base);
                }
            }
            marketSession.restock().hold(id, plugins);
        }
    }

    /**
     * A hidden base has just been paired with the host's copy of it. Two things were waiting.
     *
     * <p>A {@code STORAGE_UNLOCK} for the base can arrive before the pairing — the world delta and
     * the {@code BASE_SET} are independent messages — and {@code applyRemote} then flags it under an
     * id this engine has no market for; this is the one moment that flag can be moved. And a
     * {@code MARKET_TXN} the local player made in the same window was held rather than sent under an
     * id the host cannot resolve; this is the moment it can go.
     */
    void onMarketIdMapped(String hostMarketId, String localMarketId,
                                  String previousLocalMarketId) {
        marketSession.unlock().onMarketIdMapped(hostMarketId, localMarketId, previousLocalMarketId);
        flushHeldMarketTxns(localMarketId, previousLocalMarketId);
    }

    public void onPlayerOpenedMarket(MarketAPI market, boolean cargoUpdated) {
        if (!isActive() || campaign.isReplaying() || market == null) {
            return;
        }
        try {
            coop.career.CareerTradeReceipts.observePlanetkillerStorage(Global.getSector(),session.localPlayerId(),market);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource,"Could not read original planetkiller storage",ex);
        }
        // Phase 12c gap 2e: the host re-snapshots when the engine says the submarket plugins just
        // restocked. Without it a market the host reopened after a 30-day ship/weapon reroll kept
        // serving the guest the stock it had captured before the reroll.
        //
        // Safe against accelerated restock: broadcastMarketSnapshot re-enters
        // updateCargoPrePlayerInteraction with a zero-day sinceLastCargoUpdate, and vanilla's own
        // sub-unit guard refuses the fractional add, so the second call adds nothing. Gated on a live
        // connection so a host docking with nobody attached emits nothing.
        if (isHost() && cargoUpdated && service.isConnected() && marketAccessCheck.test(market)) {
            broadcastMarketSnapshot(market);
        }
        // Phase 24 M3: baseline the colony-management state so the close can diff against it. Both
        // roles do this -- either player manages the shared colonies from their own client.
        campaign.baselineColonyManagement(market);
        // Host-authoritative market contents are synced once, at open (never per-frame, so the trade
        // UI is never fought mid-transaction). The host's engine market IS the canonical source: the
        // guest asks the host for a snapshot and applies it to its own market once; thereafter both
        // sides apply the same per-transaction delta, so they stay consistent with no live re-sync.
        if (isGuest()) requestGuestMarketOpen(market);
        // When the host opens, its engine market is already canonical; the guest (if it later opens
        // the same market) pulls it via MARKET_OPEN. Simultaneous same-market use is prevented by
        // the Phase 10 gate, whose WAN race Phase 18 closes (the per-submarket mutex that this line
        // used to promise was cancelled on 2026-08-20 — see the Phase 18 banner).
    }

    void refreshGovernment(MarketAPI market) {
        var sector = Global.getSector();
        var ui = sector == null ? null : sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog != null && dialog.getInteractionTarget() != null && dialog.getInteractionTarget().getMarket() == market
                && dialog.getPlugin() instanceof com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl rules)
            rules.updateMemory();
    }

    /**
     * Phase 18: the local player left a market screen. Pure forwarding — the observer (the pump)
     * uses it to confirm a rejected interaction's dialog is gone; Phase 24 will diff the colony
     * state here.
     */
    public void onPlayerClosedMarket(MarketAPI market) {
        if (market == null) {
            return;
        }
        coop.career.CareerTradeReceipts.observePlanetkillerStorage(Global.getSector(),session.localPlayerId(),null);
        // Phase 32 (P1-4): the dock is over, so the next open of this market is a real one again.
        // Cleared unconditionally rather than only for a matching id: a close is a close.
        marketSession.closeDock();
        marketSession.clearBlockedStorage();
        // Vanilla has no hire event. Check the last canonical pool against the local roster.
        if (isGuest() && isActive() && !campaign.isReplaying()) {
            try {
                reportHiresOnClose(market);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource, "Failed to diff hireable pool on market close", ex);
            }
        }
        // Phase 24 M3: the colony-management diff. Runs before the observer call below so a close that
        // both ends an interaction and edited a colony reports the edit first.
        if (isActive() && !campaign.isReplaying()) {
            try {
                campaign.reportColonyManagement(market);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource,
                        "Failed to diff colony management state on market close", ex);
            }
        }
        // Phase 20 M6: the dialog is gone, so there is nothing left to gate. A snapshot that arrives
        // after this just applies to a market nobody is looking at, which is the pre-existing model.
        if (marketSession.gate().onResolved(market.getId())) {
            CoopLog.info(logSource,
                    "Coop market sync gate dropped: the dialog closed before the snapshot arrived"
                            + " market=" + market.getId());
        }
        if (marketCloseObserver == null) {
            return;
        }
        String entityId = null;
        try {
            SectorEntityToken primary = market.getPrimaryEntity();
            entityId = primary == null ? null : primary.getId();
        } catch (RuntimeException | LinkageError ex) {
            // A procgen/local market may have no primary entity; the market id alone still helps.
        }
        marketCloseObserver.accept(entityId, market.getId());
    }

    void setMarketAccessCheck(java.util.function.Predicate<MarketAPI> check) {
        marketAccessCheck = java.util.Objects.requireNonNull(check);
        enforceMarketAccess = true;
    }

    boolean marketAccessPending() {
        var sector = Global.getSector();
        if (sector != null && coop.save.CoopDebrisCargo.localHold(sector.getPersistentData())) return true;
        var ui = sector == null ? null : sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        return isActive() && (isHost() || isGuest()) && service.isConnected()
                && coop.time.CoopMarketTradePolicy.isMarket(target)
                && hasSharedSubmarket(target.getMarket()) && !marketAccessCheck.test(target.getMarket());
    }

    void tickMarketSyncGate() {
        commodityCheckout.tick();
        officerCheckout.tick();
        String openMarket = marketSession.openRequestedFor();
        if (openMarket != null && !marketSession.storageIsolatedDuringDock(openMarket)
                && campaign.storageAuthorityConflicts(openMarket)) {
            marketSession.isolateStorageForDock(openMarket);
            if (marketSession.gate().pendingMarketId() == null) announceLocalStorage();
        }
        if (marketAccessPending()) {
            holdTradeOptions();
            marketAccessHeld = true;
            return;
        }
        if (marketAccessHeld) {
            marketAccessHeld = false;
            if (!marketSession.gate().isBlocking(now())) releaseMarketSyncGate("market claim accepted/closed");
        }
        if (marketSession.gate().pendingMarketId() == null) {
            return;
        }
        if (!isGuest() || !isActive()) {
            // Re-enable first: clearing zeroes pendingMarketId, and every path that would put the
            // options back (the per-frame re-assert, the snapshot release) is gated on the gate
            // still being armed. A bare clear() therefore leaves whatever the last frame disabled
            // greyed out in a still-open dialog, forever.
            releaseMarketSyncGate("session/role lost");
            marketSession.gate().clear();
            return;
        }
        try {
            resolveConflictingStorageReceipt();
            if (marketSession.gate().pendingMarketId() == null) return;
            long nowMillis = now();
            if (enforceMarketAccess && marketSession.gate().pendingMarketId() != null
                    && !marketSession.gate().isBlocking(nowMillis)) {
                holdTradeOptions();
                if (marketSession.gate().pollTimedOut(nowMillis)) {
                    var sector = Global.getSector();
                    String pending = marketSession.gate().pendingMarketId();
                    boolean isolatedStorageOnly = pending.equals(marketSession.blockedStorageMarket())
                            && marketSession.blockedStorageCount() == 1 && campaign.storageAuthorityConflicts(pending);
                    if (sector != null && sector.getCampaignUI() != null) {
                        sector.getCampaignUI().addMessage(isolatedStorageOnly
                                ? "殖民地记录有差异，此处仓储保持隔离。"
                                : "市场库存同步超时，请离开后重试；尚未开放交易。");
                    }
                    if (isolatedStorageOnly) {
                        CoopLog.info(logSource, "Coop storage-only market remains isolated market=" + pending);
                    } else {
                        CoopLog.warn(logSource, "Coop market stock timeout: keeping trade closed market=" + pending);
                    }
                }
                return;
            }
            if (marketSession.gate().pollTimedOut(nowMillis)) {
                CoopLog.warn(logSource,
                        "Coop market sync gate timed out after " + CoopMarketSyncGate.TIMEOUT_MILLIS
                                + " ms with no MARKET_SNAPSHOT market=" + marketSession.gate().pendingMarketId()
                                + "; opening the trade screens against the local stock");
                releaseMarketSyncGate("timeout");
                return;
            }
            if (!marketSession.gate().isBlocking(nowMillis)) {
                return;
            }
            boolean gated = holdTradeOptions();
            // Only speak when there was something to hold back. A dialog with no trade options (a
            // derelict, a colony info screen) is not being gated, so announcing a sync would be noise.
            if (gated && marketSession.gate().pollAnnounce(nowMillis)) {
                announceMarketSyncing();
            }
        } catch (RuntimeException | LinkageError ex) {
            // A gate that cannot reach the UI must fail open, not wedge the dialog. Failing open
            // means putting the options back, not just forgetting the gate: the disable above may
            // already have landed before the throw (announceMarketSyncing is the likely thrower),
            // and after clear() nothing re-enables them.
            CoopLog.warn(logSource, "Failed to apply the coop market sync gate", ex);
            releaseMarketSyncGate("gate failure");
            marketSession.gate().clear();
        }
    }

    /** Re-enable whatever the gate disabled. Total: a missing dialog just means nothing to restore. */
    void releaseMarketSyncGate(String reason) {
        try {
            OptionPanelAPI options = currentOptionPanel();
            if (options != null) {
                setTradeOptionsEnabled(options, !marketAccessPending());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource,
                    "Failed to re-enable market trade options (" + reason + ")", ex);
        }
    }

    /** @return true when at least one trade option was present, i.e. the gate is actually holding. */
    boolean setTradeOptionsEnabled(OptionPanelAPI options, boolean enabled) {
        boolean any = false;
        for (String id : CoopMarketSyncGate.TRADE_OPTION_IDS) {
            if (options.hasOption(id)) {
                options.setEnabled(id, enabled);
                any = true;
            }
        }
        return any;
    }

    OptionPanelAPI currentOptionPanel() {
        SectorAPI sector = Global.getSector();
        CampaignUIAPI ui = sector == null ? null : sector.getCampaignUI();
        InteractionDialogAPI dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        return dialog == null ? null : dialog.getOptionPanel();
    }

    void announceMarketSyncing() {
        SectorAPI sector = Global.getSector();
        CampaignUIAPI ui = sector == null ? null : sector.getCampaignUI();
        InteractionDialogAPI dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        TextPanelAPI text = dialog == null ? null : dialog.getTextPanel();
        if (text != null) {
            text.addPara(CoopMarketSyncGate.SYNCING_TEXT);
        }
        CoopLog.info(logSource, "Coop market sync gate holding trade options"
                + " market=" + marketSession.gate().pendingMarketId());
    }

    /**
     * Does this market have any submarket the snapshot replaces? Total; false on any failure.
     *
     * <p>Presence, not unlock state: the guest arms its sync gate off this, and whether the host
     * will actually ship a storage snapshot is the host's call (see {@link #snapshotTargets}). The
     * degenerate market — storage present, locked, and no shop at all — resolves by the gate's own
     * timeout, the same way a procgen derelict already does.
     */
    boolean hasSharedSubmarket(MarketAPI market) {
        try {
            if (market == null) {
                return false;
            }
            for (String specId : SHARED_SUBMARKETS) {
                if (market.hasSubmarket(specId)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * A market with no cross-client identity: hidden-base markets (pirate/Luddic path) are minted on
     * whichever client built the base, so the two never share an id. Total; treated as "not hidden"
     * on any failure, which just restores the old behaviour for that market.
     */
    boolean isHiddenMarket(MarketAPI market) {
        try {
            return market != null && market.isHidden();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** Host: a player opened a market; capture the canonical stock of every shared submarket. */
    void handleMarketOpen(CoopMessages.Message message) {
        if (!isHost() || !isActive()) {
            return;
        }
        String marketId = marketSession.ids().toLocal(CoopMessages.requiredPayloadString(message, "marketId"));
        String requestedSubmarketId = CoopMessages.requiredPayloadString(message, "submarketId");
        MarketAPI market = inventory.findMarket(marketId);
        if (market == null) {
            // Expected, not an anomaly: the guest opens uncolonized/procgen entities (derelicts,
            // survey targets, ruins) whose "market" is a local, unregistered MarketAPI with no
            // counterpart in the host's economy. There is nothing canonical to snapshot, so the
            // guest's own local one stands. Debug level so a routine exploration run does not spam
            // warnings.
            CoopLog.debug(logSource,
                    "Coop MARKET_OPEN skipped: no host-side market for id=" + marketId
                            + " (uncolonized/procgen entity; the guest keeps its local one)");
            return;
        }
        // Only a full dock request represents a visit. Follow vanilla's lazy recruitment path
        // before capturing the shared pool carried on this market's open submarket.
        if (CoopMessages.SUBMARKET_ALL.equals(requestedSubmarketId) && market.hasSubmarket(Submarkets.SUBMARKET_OPEN)) {
            people.refreshForDock(market);
        }
        // Phase 20.5: a snapshot answers the player who opened the market. With one guest this is the
        // same wire bytes as a broadcast; with more, a market opened in one corner of the sector has
        // no business landing in everyone else's economy view.
        broadcastMarketSnapshot(market, message.senderId(), requestedSubmarketId);
    }

    /** Host: snapshot every shared submarket at this market and send them (host-local open). */
    void broadcastMarketSnapshot(MarketAPI market) {
        broadcastMarketSnapshot(market, null, CoopMessages.SUBMARKET_ALL);
    }

    /**
     * Host: one {@code MARKET_SNAPSHOT} per shared submarket present at this market (Phase 32).
     *
     * <p>Every snapshot of the batch carries the same {@code submarketCount}, which is how the
     * guest's {@link CoopMarketSyncGate} knows the market as a whole is canonical: releasing the
     * trade options after the first would let the player into a screen whose black market or
     * storage locker is still their own engine's roll.
     *
     * @param toSenderId          the peer that asked, or null to broadcast (a host-local market open).
     * @param requestedSubmarketId {@link CoopMessages#SUBMARKET_ALL} for every shared submarket (what
     *                             a dock asks for), or one spec id to re-snapshot only that shop.
     */
    void broadcastMarketSnapshot(MarketAPI market, String toSenderId, String requestedSubmarketId) {
        List<String> targets = inventory.snapshotTargets(market);
        if (!CoopMessages.SUBMARKET_ALL.equals(requestedSubmarketId)) {
            // A targeted request: honour it only if that shop is one this market actually shares.
            // Answering a request for local_resources (or a typo) with the open market's stock is the
            // class of silent substitution the allowlist exists to prevent.
            targets = targets.contains(requestedSubmarketId) ? List.of(requestedSubmarketId) : List.of();
            if (targets.isEmpty()) {
                CoopLog.info(logSource, "Coop MARKET_OPEN asked for submarket="
                        + requestedSubmarketId + " at market=" + market.getId()
                        + ", which is not a shared submarket here; nothing sent");
                return;
            }
        }
        if (targets.isEmpty()) {
            CoopLog.info(logSource, "Coop MARKET_OPEN: market=" + market.getId()
                    + " has no shared submarket to snapshot (storage is only shared once unlocked)");
            return;
        }
        int count = targets.size();
        for (String specId : targets) {
            // The host is canonical, so a shop must be *stocked* before it is canonical: a market the
            // host has never docked at has never had its stock generated, and snapshotting it would
            // hand the guest an empty shelf. See ensureSubmarketStocked (storage never rolls).
            inventory.ensureSubmarketStocked(market, specId);
            List<CoopMarketSync.StockItem> items = inventory.captureSubmarketStock(market, specId);
            if (Submarkets.SUBMARKET_OPEN.equals(specId)) {
                // The hireable pool is a property of the market, not of a submarket cargo, so it
                // rides exactly one snapshot of the batch rather than being replicated four times.
                items.addAll(people.captureHireablePool(market));
            }
            marketSession.sync().applySnapshot(market.getId(), specId, items);
            String encoded = CoopMarketSync.encodeStock(items);
            String prismHistory = coop.compat.CoopNexMarketCompat.PRISM_ID.equals(specId)
                    ? coop.compat.CoopNexMarketCompat.captureHistory(market) : null;
            if (Submarkets.GENERIC_MILITARY.equals(specId)) {
                sendMilitaryStock(market, toSenderId, count, items);
            } else {
                var snapshot = CoopMessages.marketSnapshot(session.sessionId(), service.nextSeq(), now(),
                        market.getId(), specId, count, encoded);
                if (prismHistory != null) snapshot = CoopMessages.withMarketPrismHistory(snapshot, prismHistory);
                sendStock(toSenderId, snapshot);
            }
            CoopLog.info(logSource, "Coop MARKET_SNAPSHOT market=" + market.getId()
                    + " submarket=" + specId + " of " + count
                    + " items=" + items.size() + " " + kindBreakdown(items));
        }
    }

    private void sendMilitaryStock(MarketAPI market, String toPlayer, int submarketCount,
                                   List<CoopMarketSync.StockItem> canonical) {
        var shop = market.getSubmarket(Submarkets.GENERIC_MILITARY);
        var sector = Global.getSector();
        for (var peer : session.peerRegistry().snapshot()) {
            String player = peer.playerId();
            if ((toPlayer != null && !toPlayer.equals(player)) || !CoopMarketTransactionReceiver.authenticatedActor(session, player)) continue;
            var access = CoopMilitaryMarketAccess.forActor(sector, shop, player);
            List<CoopMarketSync.StockItem> visible = access == null ? List.of()
                    : access.visibleStock(canonical, session.localPlayerId(), inventory);
            // An empty permission result still completes the requested dock's stock batch.
            sendStock(player, CoopMessages.marketSnapshot(session.sessionId(), service.nextSeq(), now(),
                    market.getId(), Submarkets.GENERIC_MILITARY, submarketCount,
                    CoopMarketSync.encodeStock(visible)));
        }
    }

    private void sendStock(String player, CoopMessages.Message snapshot) {
        if (coop.net.CoopReliableTextParts.send(snapshot, service::nextSeq, part -> sendTo(player, part))) return;
        var details = CoopMessages.payload(snapshot);
        CoopFeed.post("联机：库存超出同步容量 · " + details.requiredString("marketId")
                + " · " + details.requiredString("submarketId"), coop.ui.CoopColors.negativeHighlight());
    }

    /** The market's display name for a player-facing line, falling back to its id. Total. */
    String marketDisplayName(MarketAPI market) {
        try {
            if (market == null) {
                return "未知市场";
            }
            String name = market.getName();
            return name == null || name.isBlank() ? market.getId() : name;
        } catch (RuntimeException | LinkageError ex) {
            return "an unknown market";
        }
    }

    String kindBreakdown(List<CoopMarketSync.StockItem> items) {
        Map<CoopMarketSync.ItemKind, Integer> byKind = new LinkedHashMap<>();
        for (CoopMarketSync.StockItem item : items) {
            byKind.merge(item.kind(), 1, Integer::sum);
        }
        return byKind.toString();
    }

    public void onPlayerMarketTransaction(PlayerMarketTransaction transaction) {
        if (campaign.isReplaying() || !isActive() || transaction == null
                || transaction.getMarket() == null) {
            return;
        }
        // Native host trades need only an outbound inventory delta; guest trades are applied
        // on the host and forwarded to the other guests without echoing back to the buyer;
        // the host applies it to its canonical market. Since both sides started identical at open and
        // apply the same delta, displayed quantities stay consistent without any live re-sync.
        String submarketId = submarketSpecId(transaction);
        coop.career.CareerTradeReceipts.PlanetkillerStorageMove original=null;
        if (Submarkets.SUBMARKET_STORAGE.equals(submarketId)) {
            try {
                original=coop.career.CareerTradeReceipts.planetkillerStorage(Global.getSector(),session.localPlayerId(),transaction);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource,"Could not verify original planetkiller storage",ex);
            }
        }
        coop.save.CoopGuestFleetImage.recordCargoChange(Global.getSector(),session.localPlayerId());
        try {
            if (isGuest() && !holdUntilBasePaired(transaction.getMarket().getId())
                    && commodityCheckout.capture(transaction,submarketId)) return;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Could not capture the native commodity checkout", ex);
        }
        if (!Submarkets.SUBMARKET_STORAGE.equals(submarketId)) {
            try {
                coop.career.CareerTradeReceipts.market(Global.getSector(), session.localPlayerId(), transaction);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource, "Could not record native market receipt", ex);
            }
        }
        if (!isGuest()) {
            // The engine already applied this host trade. Send shelf changes without a second debit.
            if (isHost() && inventory.isSharedSubmarket(submarketId)) {
                try {
                    String id = transaction.getMarket().getId();
                    reportTransactionDeltas(transaction, id, submarketId,original);
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(logSource, "Failed to publish host market transaction", ex);
                }
            }
            // Phase 21 stats, host only: this is the host's own trade, and it is the only place the
            // credit value of one is available at all (the wire's MARKET_TXN carries per-item
            // deltas, not prices). Dedup guarantee: vanilla fires onPlayerMarketTransaction exactly
            // once per confirmed transaction, and the replay guard above has already excluded the
            // re-drive of a remote one.
            //
            // Storage is not a trade: parking your own cargo in a locker and taking it back out fires
            // this callback too, and tallying it would put a market you never traded at into the
            // "markets traded with" set. Every other submarket (open, black, military, local
            // resources) is a real trade and still counts.
            if (Submarkets.SUBMARKET_STORAGE.equals(submarketId)) {
                return;
            }
            String hostMarketId = transaction.getMarket().getId();
            long credits = (long) transaction.getCreditValue();
            campaign.trade(session.localPlayerId(), hostMarketId, credits);
            return;
        }
        String marketId = transaction.getMarket().getId();
        // Guest capture is fenced to the submarkets the host is canonical for (Phase 32's allowlist,
        // see {@link #submarketCargo(MarketAPI, String)}). The spec id is stamped on the wire, so the
        // host applies each line to the shop or locker it actually happened in -- before that stamp
        // existed the host applied everything to its open market, which is why a storage withdrawal
        // used to delete open-market stock and a deposit to invent some.
        if (submarketId == null) {
            CoopLog.warn(logSource, "Coop market transaction at market="
                    + marketId + " has no submarket; nothing reported, because there is no way to"
                    + " tell which of the host's inventories it belongs to");
            return;
        }
        if (!inventory.isSharedSubmarket(submarketId)) {
            // local_resources is a derived view of colony production, not a stocked inventory, and an
            // unknown submarket is one this build has never reasoned about. Info, not warn: this is a
            // routine and correct drop, not an anomaly.
            CoopLog.info(logSource, "Coop market transaction at market="
                    + marketId + " submarket=" + submarketId + " not reported; only "
                    + SHARED_SUBMARKETS + " are host-synced");
            return;
        }
        try {
            // Bought: item leaves the market (+qty removed from stock). Sold: it returns (-qty).
            // Storage reads the same two directions: taking a ship out of the locker is "bought"
            // (by member id), leaving one there is "sold" (with its full CoopShipDetail).
            if (!Submarkets.SUBMARKET_STORAGE.equals(submarketId) || !storageSyncBlocked(marketId)) {
                reportTransactionDeltas(transaction, marketId, submarketId,original);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to report market transaction", ex);
        }
    }

    /**
     * The spec id of the shop a transaction happened in, or {@code null} when there is none or it
     * cannot be read. Total: a broken or half-built transaction must not throw out of the vanilla
     * callback, and a {@code null} here is handled by every caller as "unknown shop".
     */
    String submarketSpecId(PlayerMarketTransaction transaction) {
        try {
            SubmarketAPI submarket = transaction == null ? null : transaction.getSubmarket();
            return submarket == null ? null : submarket.getSpecId();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Report commodity/weapon/fighter deltas from one side of a transaction (sign +1 bought, -1 sold). */
    void reportCargoDeltas(String marketId, String submarketId, CargoAPI cargo, int sign) {
        reportCargoDeltas(marketId,submarketId,cargo,sign,null);
    }

    private void reportCargoDeltas(String marketId,String submarketId,CargoAPI cargo,int sign,String warehouseMark) {
        if (cargo == null) {
            return;
        }
        for (CargoStackAPI stack : cargo.getStacksCopy()) {
            CoopMarketInventory.StackRef ref = inventory.classify(stack);
            if (ref == null) {
                continue;
            }
            int qty = Math.round(stack.getSize()) * sign;
            if (qty != 0) {
                var data=stack.isSpecialStack()?stack.getSpecialDataIfSpecial():null;
                String item=warehouseMark!=null && data!=null
                        && com.fs.starfarer.api.impl.campaign.ids.Items.PLANETKILLER.equals(data.getId())
                        && (data.getData()==null || warehouseMark.equals(data.getData()))
                        ?CoopMarketSync.specialItemId(data.getId(),warehouseMark):ref.id();
                sendMarketTxn(marketId, submarketId, ref.kind(), item, qty);
            }
        }
    }

    /**
     * Report ship deltas, one line per hull, keyed by the fleet member's id.
     *
     * <p>Member id, not variant id: a listing is a specific hull with its own D-mods and CR (see
     * {@link CoopShipDetail}), and the ids match across clients because the guest reconstructs each
     * listing with {@code setId} from the host's snapshot. So a <b>bought</b> ship is stripped from
     * the host's shelf by id, and a ship <b>sold back</b> carries its full detail blob so the host
     * shelves the battered hull the player actually handed over rather than a pristine reroll.
     *
     * <p>Storage uses the identical two directions and needs the detail for the same reason, only
     * more so: the hull the partner deposits is the only copy there is.
     */
    void reportShipDeltas(String marketId, String submarketId,
                                  List<PlayerMarketTransaction.ShipSaleInfo> ships, int sign) {
        if (ships == null) {
            return;
        }
        for (PlayerMarketTransaction.ShipSaleInfo info : ships) {
            CoopShipDetail detail = inventory.stampWireMemberId(
                    hulls.captureShipDetail(info == null ? null : info.getMember()));
            if (detail == null) {
                continue;
            }
            sendMarketTxn(marketId, submarketId, CoopMarketSync.ItemKind.SHIP, detail.memberId(), sign,
                    sign < 0 ? detail.encode() : "");
        }
    }

    void sendMarketTxn(String marketId, String submarketId, CoopMarketSync.ItemKind kind,
                               String itemId, int qty) {
        sendMarketTxn(marketId, submarketId, kind, itemId, qty, "");
    }

    /**
     * The one place a {@code MARKET_TXN} is put on the wire, and therefore the one place the local
     * market id is translated to the host's (Phase 32 addition A). Every caller passes the id its own
     * engine knows the market by; identity for everything but a mirrored hidden base.
     */
    void sendMarketTxn(String marketId, String submarketId, CoopMarketSync.ItemKind kind,
                               String itemId, int qty, String detail) {
        if (Submarkets.SUBMARKET_STORAGE.equals(submarketId) && storageSyncBlocked(marketId)) return;
        if (holdUntilBasePaired(marketId)) {
            holdMarketTxn(new HeldMarketTxn(marketId, submarketId, kind, itemId, qty, detail));
            return;
        }
        String wireMarketId = marketSession.ids().toWire(marketId);
        send(CoopMessages.marketTxn(session.sessionId(), service.nextSeq(), now(),
                wireMarketId, submarketId, kind.name(), itemId, qty, 0f, session.localPlayerId(), detail));
        CoopLog.info(logSource, "Coop MARKET_TXN sent market=" + wireMarketId
                + localSuffix(marketId, wireMarketId)
                + " submarket=" + submarketId + " " + kind + ":" + itemId + " qty=" + qty);
    }

    /**
     * Whether traffic naming this local market must wait for {@code CoopBaseAuthority} to pair the
     * base it belongs to (red-team P0-2).
     *
     * <p>The same predicate the market sync gate arms on: a hidden market this guest holds no
     * mapping for. Its id is a local {@code Misc.genUID()} draw and the host's economy resolves
     * nothing by it, so anything sent under it is refused on arrival. False on the host, where the
     * table is empty and every id is already the wire id.
     */
    boolean holdUntilBasePaired(String localMarketId) {
        if (!isGuest() || localMarketId == null || marketSession.ids().isMappedLocal(localMarketId)) {
            return false;
        }
        return isHiddenMarket(localMarket(localMarketId));
    }

    /** This engine's market with this exact local id, without any translation. */
    MarketAPI localMarket(String localMarketId) {
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null || sector.getEconomy() == null || localMarketId == null) {
                return null;
            }
            return sector.getEconomy().getMarket(localMarketId);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    void holdMarketTxn(HeldMarketTxn held) {
        marketSession.hold(held);
    }

    /**
     * Sends every held transaction for a base that has just been paired. Called from the market-id
     * mapping hook, so the delay is one {@code BASE_SET} rather than the reconcile interval.
     *
     * @param localMarketId         the id the base now answers to here
     * @param previousLocalMarketId the id it answered to before a rebuild, or null; transactions
     *                              parked under it belong to the same base and are re-stamped
     */
    void flushHeldMarketTxns(String localMarketId, String previousLocalMarketId) {
        for (HeldMarketTxn held : marketSession.takeHeldFor(localMarketId, previousLocalMarketId)) {
            sendMarketTxn(localMarketId, held.submarketId(), held.kind(), held.itemId(),
                    held.qty(), held.detail());
        }
    }

    /** {@code " (local=<id>)"} when a translation happened, empty when the two ids are the same. */
    String localSuffix(String localId, String wireId) {
        return localId == null || localId.equals(wireId) ? "" : " (local=" + localId + ")";
    }

    /** The receive-side mirror of {@link #localSuffix}: names the host id behind a local one. */
    String hostSuffix(String localId, String wireId) {
        return wireId == null || wireId.equals(localId) ? "" : " (host=" + wireId + ")";
    }

    void receiveMarketTransaction(CoopMessages.Message message) {
        if (commodityCheckout.receive(message)) return;
        if (officerCheckout.receive(message)) return;
        transactions.receive(message);
    }

    CoopMessages.Message assembleMarketTransaction(CoopMessages.Message message) {
        String sender = message.senderId();
        // Legacy in-process deliveries can be anonymous. Never allocate a network
        // fragment buffer for them or ask the peer registry for a missing identity.
        if (sender==null || sender.isBlank())
            return coop.net.CoopReliableTextParts.isPart(message) ? null : message;
        String lease = isHost() ? session.peerRegistry().peerSessionId(sender) : session.peerSessionId();
        return transactionParts.accept(sender+"|"+lease, message, now());
    }

    void applyMarketSnapshot(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        message = stockParts.accept(message.sessionId(), message, now());
        if (message == null) return;
        CoopMessages.Payload payload = CoopMessages.payload(message);
        // Phase 32 addition A: translated once, here, so everything downstream -- the in-memory
        // stock model, the engine apply and the sync gate, which was armed with the local id -- is
        // keyed the same way. Identity for every market except a mirrored hidden base.
        String wireMarketId = payload.requiredString("marketId");
        String marketId = marketSession.ids().toLocal(wireMarketId);
        String submarketId = payload.requiredString("submarketId");
        int submarketCount = (int) payload.requiredLong("submarketCount");
        if (Submarkets.SUBMARKET_STORAGE.equals(submarketId) && storageSyncBlocked(marketId)) {
            if (marketId.equals(marketSession.gate().pendingMarketId())) {
                marketSession.blockStorage(marketId, submarketCount);
                resolveConflictingStorageReceipt();
            }
            return;
        }
        if (Submarkets.SUBMARKET_STORAGE.equals(submarketId) && marketId.equals(marketSession.blockedStorageMarket())) {
            submarketCount = Math.max(submarketCount, marketSession.blockedStorageCount());
            marketSession.clearBlockedStorage();
        }
        if (!inventory.isSharedSubmarket(submarketId)) {
            // Same boundary refusal as MARKET_TXN, and for a sharper reason: a snapshot apply is a
            // full replacement, so a snapshot naming a submarket this build does not share must not
            // reach any cargo at all.
            CoopLog.warn(logSource, "Coop MARKET_SNAPSHOT refused: submarket="
                    + submarketId + " at market=" + marketId + " is not a shared inventory");
            return;
        }
        List<CoopMarketSync.StockItem> items = CoopMarketSync.decodeStock(
                payload.requiredString("stock"));
        boolean prism = coop.compat.CoopNexMarketCompat.PRISM_ID.equals(submarketId);
        var history = prism ? coop.compat.CoopNexMarketCompat.decodeHistory(
                payload.requiredString(coop.compat.CoopNexMarketCompat.HISTORY_FIELD)) : java.util.List.<String>of();
        // Validate the native plugin and history before replacing any stock.
        if (prism && coop.compat.CoopNexMarketCompat.prism(inventory.findMarket(marketId)) == null)
            throw new IllegalStateException("Prism plugin mismatch on guest");
        marketSession.sync().applySnapshot(marketId, submarketId, items);
        // One-shot apply to the guest's engine copy of that one submarket, so it shows the host's
        // canonical stock and nothing else does.
        boolean applied = inventory.applySnapshotToEngine(marketId, submarketId, items);
        if (prism && applied) coop.compat.CoopNexMarketCompat.applyHistory(inventory.findMarket(marketId), history);
        if (applied && Submarkets.SUBMARKET_STORAGE.equals(submarketId)) {
            // The host includes storage only when its locker is unlocked. Recover that flag
            // from a successful shared snapshot if a previous isolated visit ignored the delta.
            marketSession.unlock().applyRemote(marketId);
            if (marketId.equals(marketSession.openRequestedFor()))
                coop.career.CareerTradeReceipts.observePlanetkillerStorage(Global.getSector(),session.localPlayerId(),inventory.findMarket(marketId));
        }
        if (Submarkets.SUBMARKET_OPEN.equals(submarketId)) {
            // The hireable pool lives on the market, not in a submarket cargo, so it applies even
            // when the guest has no materialized open-market cargo to replace -- and it rides the
            // open-market snapshot only, which is the one the host puts it on.
            people.applyHireablePool(inventory.findMarket(marketId), items);
        }
        // Phase 20 M6: the stock is canonical now, so the trade screens open. Ordering is load-bearing
        // -- the release happens after applySnapshotToEngine, never before, so there is no frame on
        // which the options are live and the cargo is still the guest's own roll. An apply that wrote
        // nothing leaves the gate armed: its own timeout is then the thing that opens the shop, and
        // the log must not claim a success that did not happen.
        //
        // Phase 32: and it only opens once *every* submarket of this open has landed, so the player
        // is never let into a screen whose black market or locker is still their own engine's.
        //
        // Phase 32 (P2-5): the count is the *host's* submarket set. A colony or rebuilt hidden base
        // whose submarket set differs per engine leaves the guest permanently one short, and the
        // shop then opens on the gate's 5 s timeout at that one market, every dock, with nothing in
        // the log pointing at why. A snapshot that arrived and was addressed to the pending market
        // counts; whether the engine wrote is a separate fact, and it is the one that gets named.
        if (!applied) {
            CoopLog.warn(logSource, "Coop MARKET_SNAPSHOT wrote nothing:"
                    + " submarket=" + submarketId + " does not materialize at market=" + marketId
                    + hostSuffix(marketId, wireMarketId)
                    + " on this client (the host has it, this engine does not); counted toward the"
                    + " sync gate so the trade screens are not held for the full timeout");
        }
        if (marketSession.gate().onResolved(marketId, submarketId, submarketCount)) {
            finishMarketSnapshot(marketId, applied ? "snapshot applied" : "snapshot batch complete");
        }
        if (!applied) {
            return;
        }
        CoopLog.info(logSource, "Coop applied MARKET_SNAPSHOT market=" + marketId
                + hostSuffix(marketId, wireMarketId)
                + " submarket=" + submarketId + " of " + submarketCount + " items=" + items.size());
    }

    private boolean storageSyncBlocked(String market) {
        return marketSession.storageIsolatedDuringDock(market) || campaign.blocksStorage(market);
    }

    private void resolveConflictingStorageReceipt() {
        String market = marketSession.blockedStorageMarket();
        int count = marketSession.blockedStorageCount();
        if (market == null || count < 2 || !market.equals(marketSession.gate().pendingMarketId())) return;
        if (!marketSession.storageIsolatedDuringDock(market)) {
            if (!campaign.storageAuthorityConflicts(market)) return;
            // Keep this visit local-only even if the metadata commits while the core UI is open.
            marketSession.isolateStorageForDock(market);
        }
        if (marketSession.gate().onResolved(market, Submarkets.SUBMARKET_STORAGE, count)) {
            finishMarketSnapshot(market, "store snapshots complete; warehouse isolated");
        }
    }

    private void finishMarketSnapshot(String market, String reason) {
        releaseMarketSyncGate(reason);
        if (!marketSession.storageIsolatedDuringDock(market)) return;
        announceLocalStorage();
        CoopLog.info(logSource, "Coop shop snapshot batch complete with storage isolated market=" + market);
    }

    private void announceLocalStorage() {
        var sector = Global.getSector();
        var ui = sector == null ? null : sector.getCampaignUI();
        if (ui != null) ui.addMessage("殖民地记录有差异，本次停靠的仓储仅使用本地库存。");
    }

    /**
     * Phase 32: storage unlocks. Both roles poll, because either player can pay the fee; the host
     * additionally ships a once-per-session baseline of everything already unlocked, which is the
     * only way a guest joining an older campaign learns about unlocks paid before it arrived.
     */
    void tickStorageUnlock() {
        try {
            if (isHost()) {
                for (String marketId : marketSession.unlock().takeBaseline()) {
                    if (inventory.findMarket(marketId) == null) {
                        // A flag for a market this engine cannot resolve (red-team P2-6/P1-3):
                        // a pirate base destroyed campaigns ago, a decivilized colony, or a phantom
                        // some earlier version wrote under a guest-local id. Sending it makes the
                        // receiver add its own copy of the dead key, so both saves grow and the
                        // baseline burst grows with them, forever. The key itself is kept -- a
                        // market that gets rebuilt under the same id is still worth opening.
                        CoopLog.warn(logSource, "Coop STORAGE_UNLOCK baseline"
                                + " skipped: no market here for id=" + marketId);
                        continue;
                    }
                    campaign.emitWorldDeltaBaseline(CoopWorldDelta.Kind.STORAGE_UNLOCK, marketId, "true");
                }
            }
            String unlocked = marketSession.unlock().pollDockedUnlock(now());
            if (unlocked != null) {
                marketSession.noteUnlock(unlocked);
            }
            flushPendingUnlockReports();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Storage-unlock poll failed", ex);
        }
    }

    /**
     * Reports every captured unlock whose market this engine can name to the peer.
     *
     * <p>An unlock paid at a hidden base the guest has not been paired with yet stays in the queue
     * (red-team P1-3). Reporting it under the local id wrote
     * {@code coop.storageUnlocked:<guest genUID>} into the <em>host's</em> persistent data — a
     * market the host does not have and never will, which its own baseline then re-broadcast every
     * session forever — while the host's actual locker at that base stayed shut. Nothing could clean
     * that up either: the flag migration runs on the side that <em>learns</em> a mapping, and the
     * host never learns one. The local flag is already set, so the paying player's own locker is
     * open either way; only the report waits.
     */
    void flushPendingUnlockReports() {
        marketSession.flushUnlocks(this::holdUntilBasePaired, unlocked -> {
            if (marketSession.storageIsolatedDuringDock(unlocked) || campaign.storageAuthorityConflicts(unlocked)) return;
            String wireUnlocked = marketSession.ids().toWire(unlocked);
            if (campaign.emitWorldDelta(CoopWorldDelta.Kind.STORAGE_UNLOCK, wireUnlocked, "true")) {
                CoopLog.info(logSource,
                        "Coop captured STORAGE_UNLOCK market=" + wireUnlocked
                                + localSuffix(unlocked, wireUnlocked));
            }
        });
    }

    /** Phase 32: the host's commission, mirrored to the guest as one memory key. Host-only. */
    void tickCommission() {
        if (!isHost()) {
            return;
        }
        try {
            String factionId = marketSession.commission().poll(now());
            if (factionId == null) {
                return;
            }
            if (marketSession.commission().lastPollWasSessionBaseline()) {
                // The session's first read, and it goes out whatever it says and whatever the ledger
                // already holds (red-team P0-1/P1-5). After a resume the ledger's COMMISSION entry
                // is whatever the pre-outage host last polled, which is exactly the value the
                // returning peer may be wrong about.
                campaign.emitWorldDeltaBaseline(CoopWorldDelta.Kind.COMMISSION,
                        CoopCommissionSync.ENTITY_ID, factionId);
                CoopLog.info(logSource, "Coop sending COMMISSION baseline faction="
                        + CoopCommissionSync.describe(factionId));
                return;
            }
            if (campaign.emitWorldDelta(CoopWorldDelta.Kind.COMMISSION,
                    CoopCommissionSync.ENTITY_ID, factionId)) {
                CoopLog.info(logSource,
                        "Coop captured COMMISSION faction=" + CoopCommissionSync.describe(factionId));
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Commission poll failed", ex);
        }
    }

    /**
     * Bridge-only: one submarket's stock as a dock would show it.
     *
     * <p>{@code stockFirst} is the host/guest split the bridge's {@code market} verb needs. On the
     * host it is {@code true}, so this runs the same {@link #ensureSubmarketStocked} a real dock (and
     * {@link #broadcastMarketSnapshot}) runs before capturing — a market the host has never docked at
     * has no stock at all, and dumping it un-stocked would report an empty shop as canonical. That
     * generation is intended, not a bug: it is exactly what makes a host dump comparable to a guest
     * dump of the same market. On the guest it is {@code false} — the guest is not allowed to roll
     * stock, so the bridge reports its raw current cargo and lets
     * {@link #submarketStockedForBridge} say whether there is any.
     *
     * <p>{@code specId} is checked by the same allowlist the wire uses, so the bridge cannot dump
     * (or generate) a submarket the replication path would refuse to touch.
     */
    List<CoopMarketSync.StockItem> captureMarketStockForBridge(MarketAPI market, String specId,
                                                                     boolean stockFirst) {
        if (market == null) {
            return new ArrayList<>();
        }
        if (stockFirst) {
            inventory.ensureSubmarketStocked(market, specId);
        }
        List<CoopMarketSync.StockItem> items = inventory.captureSubmarketStock(market, specId);
        if (Submarkets.SUBMARKET_OPEN.equals(specId)) {
            items.addAll(people.captureHireablePool(market));
        }
        return items;
    }

    /**
     * Bridge-only: whether this client's copy of that submarket has ever been stocked. False means
     * "never docked here", which the bridge reports as {@code "stocked":false} rather than as an
     * empty shop. Storage answers on {@code getCargoNullOk()} too — a locker nobody has opened on
     * this client is genuinely nothing to compare against.
     */
    boolean submarketStockedForBridge(MarketAPI market, String specId) {
        if (market == null || !inventory.isSharedSubmarket(specId) || !market.hasSubmarket(specId)) {
            return false;
        }
        SubmarketAPI open = market.getSubmarket(specId);
        return open != null && open.getCargoNullOk() != null;
    }
    private void reportHiresOnClose(MarketAPI market) {
        people.reportHiresOnClose(market, (kind, person) -> {
            if (kind == CoopMarketSync.ItemKind.OFFICER && !holdUntilBasePaired(market.getId())
                    && officerCheckout.capture(market.getId(), person)) return;
            sendMarketTxn(market.getId(), Submarkets.SUBMARKET_OPEN, kind, person.getId(), 1, "");
        });
    }

    private boolean holdTradeOptions() {
        OptionPanelAPI options = currentOptionPanel();
        return options != null && setTradeOptionsEnabled(options, false);
    }

    private void reportTransactionDeltas(PlayerMarketTransaction transaction,String marketId,String submarketId,
                                         coop.career.CareerTradeReceipts.PlanetkillerStorageMove original) {
        reportCargoDeltas(marketId,submarketId,transaction.getBought(),+1,original!=null && !original.deposited()?original.mark():null);
        reportCargoDeltas(marketId,submarketId,transaction.getSold(),-1,original!=null && original.deposited()?original.mark():null);
        reportShipDeltas(marketId, submarketId, transaction.getShipsBought(), +1);
        reportShipDeltas(marketId, submarketId, transaction.getShipsSold(), -1);
    }

    private void requestGuestMarketOpen(MarketAPI market) {
        // Phase 32 (P1-4): one MARKET_OPEN per dock. The second vanilla callback fires from
        // inside the core trade screen, and answering it lands a full strip-and-replace of the
        // black market and the storage locker under the player's hands -- the one case the sync
        // gate cannot cover, because the gate disables dock-dialog options and the player is
        // already past them. Nothing else happens on the repeat either: the hire baseline stays
        // (no second snapshot is coming to re-add a person hired in between, and the close diff
        // still catches it) and the gate keeps its original arming clock.
        if (market.getId() != null && market.getId().equals(marketSession.openRequestedFor())) {
            CoopLog.debug(logSource,
                    "Coop MARKET_OPEN suppressed: this dock already asked for market="
                            + market.getId() + " (vanilla reports one open twice)");
            return;
        }
        marketSession.openedFor(market.getId());
        if (campaign.storageAuthorityConflicts(market.getId())) marketSession.isolateStorageForDock(market.getId());
        // Flush confirmed hires before a fresh snapshot can replace the old visit's baseline.
        // The close path can then only claim against a pool that arrived for the new visit.
        if (marketSession.hasHireBaseline(market.getId())) {
            try {
                reportHiresOnClose(market);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource,
                        "Failed to diff hireable pool on market re-open", ex);
            }
        }
        marketSession.forgetHireBaseline(market.getId());
        if (holdUntilBasePaired(market.getId())) {
            // An unpaired hidden base: the only id this engine has for it is a local genUID the
            // host's economy resolves nothing by, so the request would be answered with a debug
            // line and no snapshot (red-team P0-2). Say nothing rather than name a market that
            // does not exist over there, and leave the gate disarmed so the shop opens on this
            // engine's own stock instead of greying out for the full timeout. The next dock
            // after CoopBaseAuthority pairs the base asks normally.
            CoopLog.info(logSource, "Coop MARKET_OPEN skipped: hidden base"
                    + " not paired yet market=" + market.getId());
            return;
        }
        // Phase 32 addition A: a mirrored hidden base is the one market whose local id the
        // host's economy cannot resolve, so the request names the host's id for it. Identity for
        // everything else.
        String wireMarketId = marketSession.ids().toWire(market.getId());
        send(CoopMessages.marketOpen(session.sessionId(), service.nextSeq(), now(),
                wireMarketId, CoopMessages.SUBMARKET_ALL, session.localPlayerId()));
        CoopLog.info(logSource, "Coop MARKET_OPEN requested market="
                + wireMarketId + localSuffix(market.getId(), wireMarketId));
        // Phase 20 M6: hold the trade screens shut until that reply lands. Only for a market that
        // actually has stock to be wrong about -- a procgen derelict never gets a snapshot back,
        // and there is nothing on its dialog for the gate to disable anyway.
        //
        // Hidden markets were excluded for the same reason, one step further along: a pirate
        // or Luddic-path base market is minted locally with Misc.genUID() (vanilla
        // PirateBaseIntel / LuddicPathBaseIntel), so the guest's mirrored copy carried an id the
        // host's economy could not resolve. The old predicate armed the gate on every dock at a
        // hidden base and held the shop shut for the full timeout with no snapshot ever on its
        // way.
        //
        // Phase 32 addition A: once CoopBaseAuthority has paired this base with the host's, a
        // snapshot *is* on its way, so the gate arms for it like any other market. An unmapped
        // hidden base -- a base the guest has not reconciled yet, or one the host does not have
        // -- keeps the old exclusion, because for that one nothing is coming back.
        if (hasSharedSubmarket(market)
                && (!isHiddenMarket(market) || marketSession.ids().isMappedLocal(market.getId()))) {
            marketSession.gate().onOpenRequested(market.getId(), now());
        }
    
    }

}
