package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.campaign.listeners.ColonyDecivListener;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CargoPodsEntityPlugin;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.deciv.DecivTracker;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import coop.colony.CoopColonyIncome;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonySync;
import coop.colony.CoopExpeditionWarning;
import coop.colony.CoopExpeditionWarningSync;
import coop.colony.CoopRaidOutcomeSync;
import coop.compat.CoopNexerelinDiplomacySnapshot;
import coop.compat.CoopNexerelinOperationSnapshot;
import coop.compat.CoopNexerelinGroundBattleSnapshot;
import coop.compat.CoopNexerelinCovertActionSnapshot;
import coop.fleet.CoopGuestMirrorHandle;
import coop.rewards.CoopRewardSplitter;
import coop.ui.CoopFeed;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;
import coop.util.CoopDebug;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Phase 12 hub: replicates host-authoritative campaign state across the coop session.
 *
 * <p>Covers shared reputation ({@link CoopRepDelta}), faction-to-faction relations
 * ({@link CoopFactionRelations}), the shared mission/bar pool + first-come claims
 * ({@link CoopMissionBoardSync}), host-authoritative market contents + transactions
 * ({@link CoopMarketSync}), salvage/exploration/construction world deltas ({@link CoopWorldDelta}),
 * and world-affecting ability arbitration ({@link CoopAbilityArbiter}).
 *
 * <p><b>Authority model.</b> The host owns every shared model. It captures vanilla events through
 * {@link CoopCampaignEventListener} and broadcasts the resulting values to the guest, which applies
 * them by <em>setting</em> state rather than re-simulating. Guest-driven outcomes the host cannot
 * observe (a salvaged entity, a market transaction, an activated world ability) funnel up as a
 * single explicit report; the host integrates and re-broadcasts. The {@link ReplayGuard} ensures
 * applying a host-originated event never causes the applier to rebroadcast it.
 *
 * <p>The pure decision/model classes are unit tested; this orchestrator wires them to the live
 * engine (best-effort, defensive) and to the net service, and is exercised in the two-instance
 * smoke test.
 */
public final class CoopCampaignReplicator
        implements CoopCampaignEventListener.Sink, CoopRaidOutcomeSync.Sink, CoopColonySync.Sink,
        CoopColonyIncome.Sink {

    /**
     * Phase 32: the submarkets the host owns and replicates, in snapshot order.
     *
     * <p>Everything the market path reads or writes must name one of these — see
     * {@link #submarketCargo(MarketAPI, String)} for why the list is an allowlist rather than a
     * denylist, and why {@code local_resources} is not on it.
     */
    static final List<String> SHARED_SUBMARKETS = CoopMarketInventory.SHARED_SUBMARKETS;

    /**
     * Re-entrancy guard: while {@link #isReplaying()} the applier is mid-apply of a host-originated
     * event, so any vanilla event it triggers must not be captured and rebroadcast.
     */
    public static final class ReplayGuard {
        private int depth;

        public void begin() {
            depth++;
        }

        public void end() {
            if (depth > 0) {
                depth--;
            }
        }

        public boolean isReplaying() {
            return depth > 0;
        }
    }

    private static final CoopStoredShipDetails SHIP_DETAILS =
            new CoopStoredShipDetails(CoopCampaignReplicator.class);
    private final CoopCampaignMarketRuntime marketRuntime;

    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final ReplayGuard replayGuard = new ReplayGuard();

    private final Map<String, Float> repTable = new HashMap<>();
    // REP_DELTA and PLAYER_REP_SNAPSHOT share the host sequence space. A queued old
    // snapshot must not undo a newer standing, and one faction must not block another.
    private final Map<String, Long> repRevisions = new HashMap<>();
    private final CoopFactionRelations factionRelations = new CoopFactionRelations();
    private final CoopCommissionFactionReplay commissionFactionReplay = new CoopCommissionFactionReplay();
    private final CoopBarMissionSession barSession = new CoopBarMissionSession();
    private final CoopWorldDelta.Ledger worldLedger = new CoopWorldDelta.Ledger();
    private final CoopSkeletonNativeWrites skeletonWrites = new CoopSkeletonNativeWrites(this::findEntityForDelta);
    private final Set<String> defenderMarkersSent = new HashSet<>();
    private final Map<String, CoopWorldDelta> pendingDefenderMarkers = new LinkedHashMap<>();

    /**
     * Guest-side hire detection baseline: marketId -> (personId -> the kind it was listed as) as of
     * the last applied MARKET_SNAPSHOT. There is no vanilla hire event, so a person present here and
     * absent from the market's live hireable set at close was hired by the local player.
     */

    static final long SALVAGE_SCAN_INTERVAL_MILLIS = CoopWorldChangeWatcher.INTERVAL_MILLIS;
    private final CoopWorldChangeWatcher localWorld = new CoopWorldChangeWatcher(new WorldWatchPort());

    // Orbit-angle sync: host re-broadcasts orbiting-body angles ~1Hz so the guest can snap out the
    // small clock-drift offset that makes shared systems' planets/jumps appear at different angles.
    static final long ORBIT_SYNC_INTERVAL_MILLIS = 1000L;
    private long lastOrbitSyncMillis;
    private int lastOrbitBodyCount = -1;

    // S4-F (2026-09-14): the two player locations are not enough. A jump point whose orbit was
    // generated non-deterministically (the fringe jump-point) sits at a different ANGLE in the two
    // engines from generation onwards, and only the systems a player is standing in ever get reset.
    // So the guest jumps into a system the host is not in, arrives at its own stale copy of the
    // in-system jump-point, and one second later the first snapshot for that system teleports the
    // jump-point to the host's angle -- possibly the far side of a 14.8k-su orbit -- stranding the
    // guest in a system it can no longer back out of. The sweep is the background fix: one extra
    // jump-point-only snapshot per tick, walking every star system in turn.
    private int orbitSweepCursor;
    private int orbitSweepSystemsSent;
    private int orbitSweepJumpPointsSent;
    // Runtime addresses retain engine objects; never serialize them and recreate lazily on reuse.
    private transient CoopOrbitSystemDirectory orbitSystemDirectory;

    // Player faction standings: host re-broadcasts the full set on a slow cadence and the guest
    // force-matches it. Event-driven REP_DELTA covers host-side changes immediately; this snapshot is
    // the safety net that converges drift the host can't see (e.g. the guest's own transponder-off
    // penalties, applied independently in the guest's simulation).
    static final long PLAYER_REP_SYNC_INTERVAL_MILLIS = 30000L;
    private long lastPlayerRepSyncMillis;

    private final CoopCampaignNexMirrors nexMirrors;

    // Phase 13 skeleton mutations: campaign-objective ownership and story-gate activation are polled
    // on a slow cadence and broadcast as WORLD_DELTAs, joined in Phase 12c by planet survey levels
    // and ruins exploration. All are rare (war-sim swings are days apart; gates activate once a
    // campaign; a survey is a manual player act), so the poll is cheap: two tag lookups and one
    // planet list per location, every few seconds.
    static final long SKELETON_POLL_INTERVAL_MILLIS = 5000L;
    private final CoopSkeletonMutationWatcher skeletonWatcher = new CoopSkeletonMutationWatcher();
    private long lastSkeletonPollMillis;
    private DecivCapture decivCapture;

    // Phase 32: the two 1 Hz reconcilers that carry shared-submarket access. Storage unlock is polled
    // on both roles while a dialog is open (the fee is paid inside it and there is no event to hook);
    // the commission is host-only. Both keep their engine contact behind a seam so the decisions are
    // unit-testable, and both are emitted on the same WORLD_DELTA channel as the skeleton mutations.
    /**
     * Phase 32 addition A: the hidden-base {@code hostMarketId <-> localMarketId} table. Empty (and
     * therefore the identity function in both directions) on the host and for every market whose id
     * already agrees across the two engines, which is every market except a mirrored pirate or
     * Luddic-Path base. {@code CoopBaseAuthority} is the only writer, and {@link #dispose()} is the
     * only clearer (red-team P2-10).
     */

    /**
     * Guest, Phase 32 (P1-4): the market this dock has already asked the host about.
     *
     * <p>Vanilla reports a market open more than once per dock — the dock dialog's
     * {@code showInteractionDialog}, then the core Crew/Cargo screen's own
     * {@code reportPlayerOpenedMarketAndCargoUpdated}. The second one fires from <em>inside</em> the
     * trade screen, which is the one place {@link CoopMarketSyncGate} structurally cannot reach (it
     * disables dock-dialog option ids, and the player is already past them). Answering it means a
     * full strip-and-replace of the black market and the storage locker while the player is looking
     * at them. So one {@code MARKET_OPEN} per dock: cleared on market close, on a different market,
     * and on session teardown. Host-initiated re-snapshots are unaffected.
     */
    private final coop.fleet.CoopPlayerObserverCapture observerCapture = new coop.fleet.CoopPlayerObserverCapture(
            CoopGuestMirrorHandle::allCurrent, CoopGuestMirrorHandle::current,
            coop.seed.CoopWorldIdentityRegistry::locationKey);

    public void beforeMarketRestockSave() { marketRuntime.beforeMarketRestockSave(); }
    public void afterMarketRestockSave() { marketRuntime.afterMarketRestockSave(); }

    public void syncTradingMarkets(java.util.Set<String> activeMarkets) { marketRuntime.syncTradingMarkets(activeMarkets); }

    /**
     * Host, Phase 32 (P1-3): {@code senderId#seq} of every {@code MARKET_TXN} line already applied.
     *
     * <p>{@code MARKET_TXN} is on the pump's {@code survivesTheDropEdge} list and a peer's
     * {@code detach} requeues a partially written frame, so a line parked before a reconnect can be
     * delivered twice. Every apply is additive against a locker — a duplicated deposit is a phantom
     * hull no withdrawal can remove, a duplicated withdrawal takes a second ship — so the "the host
     * never rebroadcasts" transport argument needs an actual check behind it. Bounded to
     * {@link #MARKET_TXN_LEDGER_MAX} in insertion order: this only has to span a reconnect edge, not
     * a campaign.
     */


    /**
     * Guest {@code MARKET_TXN}s for a hidden base this engine has not been paired with yet, held
     * until it is (red-team P0-2).
     *
     * <p>A mirrored base's market id is a local {@code Misc.genUID()} draw the host's economy cannot
     * resolve, so a transaction sent during the unmapped window was <em>refused</em> by the host
     * ({@code applyItemDeltaToEngine} logs and returns false) while the guest's own engine had
     * already moved the goods. The first snapshot after the mapping landed then full-replaced the
     * guest's locker with the host's, which never saw the deposit — the cargo was gone from both
     * engines. Holding is the only safe answer: a transaction is a delta, so it cannot be re-derived
     * later from state the way a snapshot can.
     */
    /**
     * Bound on the above. The window is one {@code BASE_SET} wide, so a handful is the realistic
     * worst case; the cap only exists so a mapping that never lands cannot grow this without limit.
     */
    static final int MAX_HELD_MARKET_TXNS = CoopCampaignMarketRuntime.MAX_HELD_MARKET_TXNS;
    /**
     * Storage unlocks captured at a hidden base this engine has not been paired with yet, retried on
     * every poll until it is (red-team P1-3). Sending one under the local id put a permanent phantom
     * {@code coop.storageUnlocked:<guest genUID>} key into the host's save — a market the host does
     * not have and never will, re-broadcast in its baseline every session forever — and left the
     * host's own locker at that base shut, so the shared fee bought one side's access.
     */


    // Phase 24 milestone 1: player raids/bombardments against colonies. Bidirectional -- whoever
    // performs the act captures the vanilla outcome and reports it; the host canonicalizes and
    // rebroadcasts, and the ledger absorbs the echo on the originator.
    private final CoopRaidOutcomeSync.Ledger raidLedger = new CoopRaidOutcomeSync.Ledger();
    private CoopRaidOutcomeSync.HostileActCapture raidCapture;

    // Phase 24 milestone 2: colony lifecycle. Same bidirectional shape as the raid channel -- the
    // colonizing player captures the finished colony, the host canonicalizes and rebroadcasts, the
    // ledger absorbs the echo. Founding is captured a frame late, so the capture needs a tick.
    private boolean colonyRecoveryBlocksMarket(String localMarketId) {
        return isGuest() && localMarketId != null && colonyRecovery().blocksStorageMarket(localMarketId);
    }


    // Phase 24 milestone 3: colony management. Bidirectional like the two channels above -- whoever
    // edited the colony ships the resulting absolute state, the host canonicalizes and rebroadcasts,
    // the ledger absorbs the echo. The Phase 10 interaction gate is a global first-come lockout on
    // dialogs, so the two players are never in colony screens at once and there is no conflict to
    // resolve.
    //
    // Two capture routes into one send helper: the content poll is the primary one (it is the only
    // route that sees a colony managed remotely from the command UI, which docks nowhere and fires no
    // market callback), and the open/close diff is the low-latency assist for the docked case vanilla
    // does report. See CoopColonyManagement.
    /**
     * The engine write for one inbound {@code COLONY_MGMT}, as a seam. Production is
     * {@code CoopColonyManagement::applyToEngine}; a test swaps in an apply that fails, because the
     * failure path (suppress the market's poll instead of re-reporting the stale state) is not
     * reachable through a proxy market that behaves.
     */
    /**
     * Colony-management poll cadence. Two seconds is the same figure the bar pool uses and is well
     * inside human reaction time for "I toggled free port and my partner's colony followed"; the tick
     * itself is a walk of the player's colonies reading a few fields each.
     */
    static final long COLONY_MGMT_POLL_INTERVAL_MILLIS = 2000L;

    // Phase 24 milestone 3: colony income. No money crosses the wire -- both engines pay their own
    // player the full local colony net at month end, and each deducts its own half. COLONY_INCOME
    // carries the host's figure for drift logging only. See CoopColonyIncome.
    /** Month-end banners, queued because a month can end on a frame with no campaign UI yet. */
    static final int MAX_PENDING_INCOME_BANNERS = 8;
    private final CoopCampaignColonySession colonySession = new CoopCampaignColonySession(MAX_PENDING_INCOME_BANNERS);
    private final CoopCampaignColonyGovernance colonyGovernance;
    /** Guest side of the income drift line: the two halves arrive in either order. */

    // Phase 24 milestone 3: NPC threats against player colonies. Host-only simulation, so the host
    // scans its intel manager on a low-rate tick and broadcasts the whole set on hash change; the
    // guest reconciles its coop-owned warning intel against it. Same shape as Phase 13's BASE_SET.

    // Phase 12c bar pool: the host polls the global portside bar pool and pushes the ordered list on
    // change. Two seconds is well inside a dock-to-bar-click, and the pool only ever changes on
    // BarEventManager's 0.4-0.6 day generation tick or when someone accepts an offer.
    static final long BAR_POOL_POLL_INTERVAL_MILLIS = 2000L;
    /** The bar pool is sector-global, so its snapshot has no owning market. */
    static final String BAR_POOL_MARKET_ID = "";
    public void setAcceptedMissionObserver(java.util.function.Consumer<com.fs.starfarer.api.impl.campaign.missions.hub.HubMission> observer) {
        barSession.setAcceptedObserver(observer);
    }
    private void observeAcceptedMission(String id) { barSession.observeAcceptedMission(id); }

    private CoopCampaignEventListener listener;
    private boolean factionRelationsSeeded;

    private final Map<CoopMessages.Type, Consumer<CoopMessages.Message>> inboundHandlers;

    public CoopCampaignReplicator(CoopNetService service, CoopSessionState session) {
        this((CoopMessageTransport) service, session);
    }

    public CoopCampaignReplicator(CoopMessageTransport service, CoopSessionState session) {
        this(service, session, System::currentTimeMillis);
    }

    public CoopCampaignReplicator(CoopNetService service, CoopSessionState session, LongSupplier clock) {
        this((CoopMessageTransport) service, session, clock);
    }

    public CoopCampaignReplicator(CoopMessageTransport service, CoopSessionState session, LongSupplier clock) {
        this.service = CoopWorldWire299.outboundTransport(Objects.requireNonNull(service, "service"),
                coop.seed.CoopWorldIdentityRegistry::wireIndexOrNull);
        this.session = Objects.requireNonNull(session, "session");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.colonyGovernance = new CoopCampaignColonyGovernance(this.service, this.session, this::colonyRecoveryBlocksMarket);
        this.marketRuntime = new CoopCampaignMarketRuntime(this.service, this.session, this.clock,
                new MarketPorts(), SHIP_DETAILS, CoopCampaignReplicator.class);
        this.nexMirrors = new CoopCampaignNexMirrors(this.service, this.session,
                () -> this.clock.getAsLong(), () -> replayGuard.isReplaying());
        inboundHandlers = createInboundHandlers();
        configureDirectedCredits();
        // Learning a mapping is the moment everything that was waiting on this base can proceed.
        marketRuntime.bindMappings();
        // Phase 32 addition B: the transport tells the credit transfer about every queued message it
        // throws away, so an undelivered grant is refunded rather than deleted. A lambda rather than
        // the transfer itself, because replaceCreditTransferEngineForTest swaps the instance and the
        // registration has to follow the swap.
        service.setOutboundDiscardListener(
                (message, cause) -> creditTransfer.onOutboundDiscarded(message, cause));
    }


    /**
     * The hidden-base market-id table (Phase 32 addition A). Written by {@code CoopBaseAuthority},
     * read here and by the Phase 30 bridge dump.
     */
    public CoopMarketIds marketIds() {
        return marketRuntime.ids();
    }

    // ---- Listener lifecycle -------------------------------------------------------------------

    /** Registers the campaign event listener on the sector (idempotent). */
    public void registerOn(SectorAPI sector) {
        if (sector == null || listener != null) {
            return;
        }
        listener = new CoopCampaignEventListener(this);
        sector.addTransientListener(listener);
        // Session start: re-arm the bar-pool rebroadcast so a (re)joining guest gets a warm pool on
        // the first poll rather than waiting for the host's next offer to spawn or expire.
        barSession.resetPoolForRegistration();
        // CargoScreenListener is dispatched through the listener manager, not the campaign-event
        // list, so it needs its own transient registration (Phase 12d: cargo pod replication).
        try {
            sector.getListenerManager().addListener(listener, true);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Could not register coop cargo-screen listener; pod replication will not fire", ex);
        }
        // Deciv capture is its own listener interface (ColonyDecivListener), dispatched through the
        // listener manager rather than the campaign-event list.
        try {
            decivCapture = new DecivCapture();
            sector.getListenerManager().addListener(decivCapture, true);
        } catch (RuntimeException | LinkageError ex) {
            decivCapture = null;
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Could not register coop deciv listener; DECIV world-deltas will not fire", ex);
        }
        // Phase 24 M1: raids/bombardments arrive on their own vanilla listener interface, also via
        // the listener manager rather than the campaign-event list.
        try {
            raidCapture = new CoopRaidOutcomeSync.HostileActCapture(this);
            sector.getListenerManager().addListener(raidCapture, true);
        } catch (RuntimeException | LinkageError ex) {
            raidCapture = null;
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Could not register coop hostile-act listener; RAID_RESULT will not fire", ex);
        }
        // Phase 24 M2: colonization/abandonment is a third listener-manager interface.
        try {
            colonySession.lifecycleCapture(new CoopColonySync.ColonizationCapture(this));
            sector.getListenerManager().addListener(colonySession.lifecycleCapture(), true);
        } catch (RuntimeException | LinkageError ex) {
            colonySession.lifecycleCapture(null);
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Could not register coop colonization listener; COLONY_FOUNDED will not fire", ex);
        }
        // Phase 24 M3: the month-end callback exists only on EconomyTickListener -- the
        // CampaignEventListener path this class already rides reports economy *ticks* and nothing
        // else -- so the income split needs its own listener-manager registration.
        try {
            colonySession.incomeCapture(new CoopColonyIncome.MonthEndCapture(this));
            sector.getListenerManager().addListener(colonySession.incomeCapture(), true);
        } catch (RuntimeException | LinkageError ex) {
            colonySession.incomeCapture(null);
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Could not register coop economy month-end listener; colony income will not split", ex);
        }
        // Phase 24 M3: a (re)start re-arms the host's warning rebroadcast so a fresh connection gets
        // the full set, and drops any management baseline left over from the last session. The
        // management poll re-arms too: a hash from the last session says nothing about what the peer
        // on the other end of this connection holds, and the host's first tick after the edge
        // re-sends every colony to heal whatever diverged while the channel was down.
        colonySession.resetManagementForRegistration();
        resetExpeditionWarningStreams();
        // S4-F: a session start is a new sector as far as the sweep is concerned (a fresh save, or a
        // rejoin into a campaign whose systems this replicator has never covered), so the cursor
        // restarts at the first system and the cycle counters restart with it.
        resetOrbitSweep();
        nexMirrors.reset();
        CoopLog.info(CoopCampaignReplicator.class, "Coop campaign event listener registered");
    }

    /** Removes the listener and clears replicated state on session end. */
    public void dispose(SectorAPI sector) {
        colonyGovernance.reset();
        coop.colony.CoopColonyCapacity.apply(sector, 1);
        marketRuntime.clearBlockedStorage();
        colonySession.closeExistingRecovery();
        marketRuntime.releaseRestockHolds();
        barSession.clearHostBounties(sector);
        if (sector != null && listener != null) {
            try {
                sector.removeListener(listener);
            } catch (RuntimeException ex) {
                CoopLog.warn(CoopCampaignReplicator.class, "Failed to remove coop campaign listener", ex);
            }
            try {
                sector.getListenerManager().removeListener(listener);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class,
                        "Failed to remove coop cargo-screen listener", ex);
            }
        }
        if (sector != null && decivCapture != null) {
            try {
                sector.getListenerManager().removeListener(decivCapture);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class, "Failed to remove coop deciv listener", ex);
            }
        }
        if (sector != null && raidCapture != null) {
            try {
                sector.getListenerManager().removeListener(raidCapture);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class, "Failed to remove coop hostile-act listener", ex);
            }
        }
        if (sector != null && colonySession.lifecycleCapture() != null) {
            try {
                sector.getListenerManager().removeListener(colonySession.lifecycleCapture());
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class,
                        "Failed to remove coop colonization listener", ex);
            }
        }
        if (sector != null && colonySession.incomeCapture() != null) {
            try {
                sector.getListenerManager().removeListener(colonySession.incomeCapture());
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class,
                        "Failed to remove coop economy month-end listener", ex);
            }
        }
        colonySession.clearIncomeCapture();
        colonySession.resetManagementForTeardown();
        colonySession.clearIncomeState();
        // The mirrored warnings are coop-owned intel with no meaning outside a session, and leaving
        // them in the save would show the player a frozen countdown for a threat they cannot see.
        // The entries' own staleness timer is the backstop for a teardown that never runs.
        clearMirroredExpeditionWarnings(sector);
        resetExpeditionWarningStreams();
        colonySession.clearDesiredWarnings();
        if (raidCapture != null) {
            raidCapture.reset();
        }
        raidCapture = null;
        raidLedger.clear();
        colonySession.clearLifecycleState();
        decivCapture = null;
        listener = null;
        factionRelationsSeeded = false;
        lastPlayerRepSyncMillis = 0L;
        nexMirrors.reset();
        lastSkeletonPollMillis = 0L;
        resetOrbitSweep();
        marketRuntime.rearmStorageUnlock();
        reportUnflushedBaseTraffic();
        // The table names this campaign's live base markets; CoopBaseAuthority refills it from the
        // host's post-reconnect BASE_SET. This is the ONLY place it is cleared (red-team P2-10):
        // CoopBaseAuthority.reset() runs on a narrower edge and used to wipe it mid-session.
        marketRuntime.clearMappings();
        // Before the reset, and for the same reason clearMirroredExpeditionWarnings runs above: the
        // mirrored commission is a write into the campaign's saved character memory, so leaving it
        // would hand the guest permanent military-submarket access to a faction it never signed with.
        // No-op unless this engine is the one that mirrored it.
        marketRuntime.clearCommissionMirror();
        barSession.resetPoolForTeardown();
        skeletonWatcher.clear();
        repTable.clear();
        repRevisions.clear();
        factionRelations.clear();
        commissionFactionReplay.clear();
        barSession.clearClaimsForSessionEnd();
        marketRuntime.resetMarketState();
        // Same rule as tickMarketSyncGate: put the trade options back before forgetting the gate,
        // or a teardown mid-dock leaves them greyed out with nothing left to re-enable them.
        marketRuntime.releaseGateForTeardown();
        worldLedger.clear();
        defenderMarkersSent.clear();
        pendingDefenderMarkers.clear();
        // Salvage-watcher baseline too: leaving it populated meant that on reconnect in the same
        // system, every entity consumed last session looked "newly missing" and was re-reported as a
        // fresh WORLD_DELTA(CONSUME). Clearing forces a silent re-seed on the next tick.
        localWorld.clear();
        // Grant ids are minted per session and saved nowhere, so a new session cannot collide with
        // one of these and keeping them would only pin memory.
        creditTransfer.clear();
    }

    public boolean isRegistered() {
        return listener != null;
    }

    // ---- Inbound routing ----------------------------------------------------------------------

    /** Routes a campaign-replication message. Returns true if it was a Phase 12 message type. */
    public boolean handle(CoopMessages.Message message) {
        Objects.requireNonNull(message, "message");
        var addressIndex=coop.seed.CoopWorldIdentityRegistry.wireIndexOrNull();
        if(addressIndex!=null && isActive() && CoopWorldWire299.supports(message.type())) {
            try { message=CoopWorldWire299.inbound(message,addressIndex); }
            catch(IllegalArgumentException invalid) {
                CoopLog.warn(CoopCampaignReplicator.class,"Coop deferred unresolved world address type="+message.type(),invalid);
                return true;
            }
        }
        Consumer<CoopMessages.Message> handler = inboundHandlers.get(message.type());
        if (handler == null) return false;
        handler.accept(message);
        return true;
    }

    public Set<CoopMessages.Type> inboundTypes() {
        return inboundHandlers.keySet();
    }

    private Map<CoopMessages.Type, Consumer<CoopMessages.Message>> createInboundHandlers() {
        var routes = new EnumMap<CoopMessages.Type, Consumer<CoopMessages.Message>>(CoopMessages.Type.class);
        routes.put(CoopMessages.Type.REP_DELTA, this::applyRepDelta);
        routes.put(CoopMessages.Type.GUEST_REP_DELTA, this::handleGuestRepDelta);
        routes.put(CoopMessages.Type.PLAYER_REP_SNAPSHOT, this::applyPlayerRepSnapshot);
        routes.put(CoopMessages.Type.NEX_DIPLOMACY_SNAPSHOT, this::applyNexerelinDiplomacySnapshot);
        routes.put(CoopMessages.Type.NEX_OPERATION_INTEL_SNAPSHOT, this::applyNexerelinOperationIntelSnapshot);
        routes.put(CoopMessages.Type.NEX_GROUND_BATTLE_SNAPSHOT, this::applyNexerelinGroundBattleSnapshot);
        routes.put(CoopMessages.Type.NEX_COVERT_ACTION_SNAPSHOT, this::applyNexerelinCovertActionSnapshot);
        routes.put(CoopMessages.Type.FACTION_REL_DELTA, this::applyFactionRelDelta);
        routes.put(CoopMessages.Type.MISSION_POOL_SNAPSHOT, this::applyMissionPool);
        routes.put(CoopMessages.Type.MISSION_CLAIM_REQUEST, this::hostHandleMissionClaim);
        routes.put(CoopMessages.Type.MISSION_CLAIM_ACCEPT, this::guestApplyMissionAccept);
        routes.put(CoopMessages.Type.MISSION_CLAIM_REJECT, this::guestApplyMissionReject);
        routes.put(CoopMessages.Type.MARKET_OPEN, marketRuntime::handleMarketOpen);
        routes.put(CoopMessages.Type.MARKET_SNAPSHOT, marketRuntime::applyMarketSnapshot);
        routes.put(CoopMessages.Type.MARKET_TXN, marketRuntime::receiveMarketTransaction);
        routes.put(CoopMessages.Type.WORLD_DELTA, this::handleWorldDelta);
        routes.put(CoopMessages.Type.RAID_RESULT, this::handleRaidResult);
        routes.put(CoopMessages.Type.COLONY_FOUNDED, this::handleColonyLifecycle);
        routes.put(CoopMessages.Type.COLONY_ABANDONED, this::handleColonyLifecycle);
        routes.put(CoopMessages.Type.COLONY_MGMT, this::handleColonyMgmt);
        routes.put(CoopMessages.Type.COLONY_GOVERNANCE, message -> colonyGovernance.handle(message, Global.getSector()));
        routes.put(CoopMessages.Type.COLONY_INCOME, this::handleColonyIncome);
        routes.put(CoopMessages.Type.EXPEDITION_WARNING, this::handleExpeditionWarning);
        routes.put(CoopMessages.Type.ABILITY_ACTIVATE, this::hostHandleAbilityActivate);
        routes.put(CoopMessages.Type.ORBIT_SNAPSHOT, this::applyOrbitSnapshot);
        routes.put(CoopMessages.Type.CREDITS_GRANT, this::handleCreditsGrant);
        return Map.copyOf(routes);
    }

    // ---- Reputation (host capture -> guest apply) ---------------------------------------------

    @Override
    public void onPlayerReputationChange(String factionId, float delta) {
        if (replayGuard.isReplaying() || !isActive() || factionId == null
                || CoopPersonalReputation.isMutating(Global.getSector(), CoopRepDelta.TargetType.FACTION, factionId)) {
            return;
        }
        try {
            if (isHost()) {
                float resulting = playerRelationshipTo(factionId);
                repTable.put(CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.FACTION, factionId), resulting);
                send(CoopMessages.repDelta(session.sessionId(), service.nextSeq(), now(),
                        CoopRepDelta.TargetType.FACTION.name(), factionId, delta, resulting));
                CoopLog.info(CoopCampaignReplicator.class, "Coop REP_DELTA faction=" + factionId
                        + " delta=" + delta + " resulting=" + resulting);
            } else if (isGuest()) {
                // The guest forwards its own earned/lost faction rep to the host, which folds the DELTA
                // (not the resulting value: per-client baselines differ) into the canonical standing and
                // rebroadcasts the authoritative result. The replayGuard check above means changes the
                // guest applied from a host message are never re-reported.
                send(CoopMessages.guestRepDelta(session.sessionId(), service.nextSeq(), now(),
                        CoopRepDelta.TargetType.FACTION.name(), factionId, delta));
                CoopLog.info(CoopCampaignReplicator.class, "Coop GUEST_REP_DELTA faction=" + factionId
                        + " delta=" + delta);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to capture faction reputation change", ex);
        }
    }

    @Override
    public void onPlayerReputationChange(PersonAPI person, float delta) {
        if (replayGuard.isReplaying() || !isActive() || person == null) {
            return;
        }
        try {
            String personId = person.getId();
            var sector = Global.getSector();
            if (CoopPersonalReputation.isMutating(sector, CoopRepDelta.TargetType.PERSON, personId)) return;
            if (personId != null && person.getRelToPlayer() != null && (isHost()
                    || !CoopPersonalReputation.hasPersonalStanding(sector, session.localPlayerId(), CoopRepDelta.TargetType.PERSON, personId))) {
                rememberPersonReputation(personId, person.getRelToPlayer().getRel());
            }
            if (isHost()) {
                float resulting = person.getRelToPlayer() != null ? person.getRelToPlayer().getRel() : delta;
                repTable.put(CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.PERSON, personId), resulting);
                send(CoopMessages.repDelta(session.sessionId(), service.nextSeq(), now(),
                        CoopRepDelta.TargetType.PERSON.name(), personId, delta, resulting));
                CoopLog.info(CoopCampaignReplicator.class, "Coop REP_DELTA person=" + personId
                        + " delta=" + delta + " resulting=" + resulting);
            } else if (isGuest()) {
                send(CoopMessages.guestRepDelta(session.sessionId(), service.nextSeq(), now(),
                        CoopRepDelta.TargetType.PERSON.name(), personId, delta));
                CoopLog.info(CoopCampaignReplicator.class, "Coop GUEST_REP_DELTA person=" + personId
                        + " delta=" + delta);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to capture person reputation change", ex);
        }
    }

    private void applyRepDelta(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopRepDelta.TargetType type = CoopRepDelta.TargetType.valueOf(
                payload.requiredString("targetType"));
        String targetId = payload.requiredString("targetId");
        float resulting = payload.requiredFloat("resultingValue");
        String revisionKey=CoopRepDelta.relationshipKey(type,targetId);
        if(message.seq()<=repRevisions.getOrDefault(revisionKey,-1L))return;
        repTable.put(revisionKey, resulting);
        if(type==CoopRepDelta.TargetType.PERSON)rememberPersonReputation(targetId,resulting);
        boolean appliedToEngine = false;
        replayGuard.begin();
        try {
            if (type == CoopRepDelta.TargetType.FACTION) {
                FactionAPI player = playerFaction();
                if (player != null) {
                    player.setRelationship(targetId, CoopPersonalReputation.project(Global.getSector(), session.localPlayerId(),
                            type, targetId, resulting, player.getRelationship(targetId)));
                    appliedToEngine = true;
                }
            } else {
                PersonAPI person = findPerson(targetId);
                if (person != null && person.getRelToPlayer() != null) {
                    var relationship = person.getRelToPlayer();
                    relationship.setRel(CoopPersonalReputation.project(Global.getSector(), session.localPlayerId(),
                            type, targetId, resulting, relationship.getRel()));
                    appliedToEngine = true;
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply REP_DELTA", ex);
            return;
        } finally {
            replayGuard.end();
        }
        repRevisions.put(revisionKey,message.seq());
        if (appliedToEngine) {
            CoopLog.info(CoopCampaignReplicator.class, "Coop applied REP_DELTA " + type + ":" + targetId
                    + " -> " + resulting);
        } else {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop REP_DELTA stored but target missing "
                    + type + ":" + targetId + " -> " + resulting);
        }
    }

    /**
     * Host: a guest-earned/lost reputation increment. Folds the DELTA into the canonical target
     * relationship (current + delta, clamped) and rebroadcasts the resulting value so the guest
     * converges without trusting the guest's local baseline.
     */
    private void handleGuestRepDelta(CoopMessages.Message message) {
        if (!isHost() || !isActive()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopRepDelta.TargetType type = CoopRepDelta.TargetType.valueOf(
                payload.requiredString("targetType"));
        String targetId = payload.requiredString("targetId");
        float delta = payload.requiredFloat("delta");
        if (type == CoopRepDelta.TargetType.FACTION) {
            handleGuestFactionRepDelta(targetId, delta);
        } else {
            handleGuestPersonRepDelta(targetId, delta);
        }
    }

    private void handleGuestFactionRepDelta(String factionId, float delta) {
        FactionAPI player = playerFaction();
        if (player == null) {
            return;
        }
        float resulting = clampRelationship(player.getRelationship(factionId) + delta);
        // Suppress the host's own listener in case setRelationship fires it, so we send exactly one
        // authoritative REP_DELTA below rather than risk a duplicate.
        replayGuard.begin();
        try {
            player.setRelationship(factionId, resulting);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply GUEST_REP_DELTA", ex);
            return; // Do not announce a canonical result the native relationship rejected.
        } finally {
            replayGuard.end();
        }
        repTable.put(CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.FACTION, factionId), resulting);
        send(CoopMessages.repDelta(session.sessionId(), service.nextSeq(), now(),
                CoopRepDelta.TargetType.FACTION.name(), factionId, delta, resulting));
        CoopLog.info(CoopCampaignReplicator.class, "Coop applied GUEST_REP_DELTA faction=" + factionId
                + " delta=" + delta + " -> " + resulting);
    }

    private void handleGuestPersonRepDelta(String personId, float delta) {
        PersonAPI person = findPerson(personId);
        if (person == null || person.getRelToPlayer() == null) {
            float before=savedPersonReputation().getOrDefault(personId,CoopRepDelta.relationship(repTable,CoopRepDelta.TargetType.PERSON,personId));
            float value=clampRelationship(before+delta);rememberPersonReputation(personId,value);
            repTable.put(CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.PERSON,personId),value);
            send(CoopMessages.repDelta(session.sessionId(),service.nextSeq(),now(),CoopRepDelta.TargetType.PERSON.name(),personId,delta,value));
            CoopLog.info(CoopCampaignReplicator.class,"Coop person reputation deferred until native giver exists id="+personId+" resulting="+value);
            return;
        }
        float resulting = clampRelationship(person.getRelToPlayer().getRel() + delta);
        // Suppress the host's own listener in case setRel fires it; the host sends the one canonical
        // REP_DELTA below.
        replayGuard.begin();
        try {
            person.getRelToPlayer().setRel(resulting);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply GUEST_REP_DELTA", ex);
            return; // Do not announce a canonical result the native relationship rejected.
        } finally {
            replayGuard.end();
        }
        rememberPersonReputation(personId,resulting);
        repTable.put(CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.PERSON, personId), resulting);
        send(CoopMessages.repDelta(session.sessionId(), service.nextSeq(), now(),
                CoopRepDelta.TargetType.PERSON.name(), personId, delta, resulting));
        CoopLog.info(CoopCampaignReplicator.class, "Coop applied GUEST_REP_DELTA person=" + personId
                + " delta=" + delta + " -> " + resulting);
    }

    /** Host: broadcast the full set of player faction standings on a slow cadence (drift safety net). */
    public void tickPlayerRepSync() {
        tickDeferredPersonReputation();
        if (!isHost() || replayGuard.isReplaying() || !isActive()) {
            return;
        }
        long nowMillis = now();
        try {
            commissionFactionReplay.tick(Global.getSector(), service, session, nowMillis);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Commission faction standing capture failed", ex);
        }
        if (nowMillis - lastPlayerRepSyncMillis < PLAYER_REP_SYNC_INTERVAL_MILLIS) {
            return;
        }
        lastPlayerRepSyncMillis = nowMillis;
        try {
            SectorAPI sector = Global.getSector();
            FactionAPI player = sector == null ? null : sector.getPlayerFaction();
            if (player == null) {
                return;
            }
            Map<String, Float> standings = new LinkedHashMap<>();
            for (FactionAPI faction : sector.getAllFactions()) {
                if (faction.getId().equals(player.getId())) {
                    continue; // standing to self is constant
                }
                float value = player.getRelationship(faction.getId());
                standings.put(faction.getId(), value);
                repTable.put(CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.FACTION, faction.getId()), value);
            }
            send(CoopMessages.playerRepSnapshot(session.sessionId(), service.nextSeq(), nowMillis,
                    CoopRepDelta.encodeFactionStandings(standings)));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Player reputation snapshot capture failed", ex);
        }
    }

    // Read-only Nex synchronization keeps its original per-frame public entry points.
    public void tickNexerelinDiplomacySync() {
        nexMirrors.tickNexerelinDiplomacySync();
    }
    private void applyNexerelinDiplomacySnapshot(CoopMessages.Message message) {
        nexMirrors.applyNexerelinDiplomacySnapshot(message);
    }
    public CoopNexerelinDiplomacySnapshot nexerelinDiplomacyMirror() {
        return nexMirrors.nexerelinDiplomacyMirror();
    }
    public void forceResendNexerelinDiplomacySnapshot() {
        nexMirrors.forceResendNexerelinDiplomacySnapshot();
    }
    public void tickNexerelinOperationIntelSync() {
        nexMirrors.tickNexerelinOperationIntelSync();
    }
    private void applyNexerelinOperationIntelSnapshot(CoopMessages.Message message) {
        nexMirrors.applyNexerelinOperationIntelSnapshot(message);
    }
    public CoopNexerelinOperationSnapshot nexerelinOperationIntelView() {
        return nexMirrors.nexerelinOperationIntelView();
    }
    public void forceResendNexerelinOperationIntelSnapshot() {
        nexMirrors.forceResendNexerelinOperationIntelSnapshot();
    }
    public void tickNexerelinGroundBattleSync() {
        nexMirrors.tickNexerelinGroundBattleSync();
    }
    private void applyNexerelinGroundBattleSnapshot(CoopMessages.Message message) {
        nexMirrors.applyNexerelinGroundBattleSnapshot(message);
    }
    public CoopNexerelinGroundBattleSnapshot nexerelinGroundBattleView() {
        return nexMirrors.nexerelinGroundBattleView();
    }
    public void forceResendNexerelinGroundBattleSnapshot() {
        nexMirrors.forceResendNexerelinGroundBattleSnapshot();
    }
    public void tickNexerelinCovertActionSync() {
        nexMirrors.tickNexerelinCovertActionSync();
    }
    private void applyNexerelinCovertActionSnapshot(CoopMessages.Message message) {
        nexMirrors.applyNexerelinCovertActionSnapshot(message);
    }
    public CoopNexerelinCovertActionSnapshot nexerelinCovertActionView() {
        return nexMirrors.nexerelinCovertActionView();
    }
    public void forceResendNexerelinCovertActionSnapshot() {
        nexMirrors.forceResendNexerelinCovertActionSnapshot();
    }

    /** Guest: force player faction standings to the host's values (overwrites any local drift). */
    private void applyPlayerRepSnapshot(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        Map<String, Float> standings = CoopRepDelta.decodeFactionStandings(
                CoopMessages.requiredPayloadString(message, "reps"));
        FactionAPI player = playerFaction();
        if (player == null) {
            return;
        }
        int changed = 0;
        replayGuard.begin();
        try {
            for (Map.Entry<String, Float> entry : standings.entrySet()) {
                String factionId = entry.getKey();
                float target = entry.getValue();
                String revisionKey=CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.FACTION,factionId);
                if(message.seq()<=repRevisions.getOrDefault(revisionKey,-1L))continue;
                repTable.put(revisionKey, target);
                float live = player.getRelationship(factionId);
                float projected = CoopPersonalReputation.project(Global.getSector(), session.localPlayerId(),
                        CoopRepDelta.TargetType.FACTION, factionId, target, live);
                if (Math.abs(live - projected) > 0.0001f) {
                    player.setRelationship(factionId, projected);
                    changed++;
                }
                repRevisions.put(revisionKey,message.seq());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply PLAYER_REP_SNAPSHOT", ex);
        } finally {
            replayGuard.end();
        }
        if (changed > 0) {
            CoopLog.info(CoopCampaignReplicator.class, "Coop applied PLAYER_REP_SNAPSHOT corrected="
                    + changed + "/" + standings.size() + " faction standings");
        }
    }

    // ---- Faction-to-faction relations ---------------------------------------------------------
    // No vanilla event reports inter-faction standing changes, so the host diffs all faction pairs
    // on each economy tick (bounded by faction count, daily cadence) and broadcasts only changes.

    @Override
    public void onEconomyTick(int iterIndex) {
        if (!isHost() || replayGuard.isReplaying() || !isActive()) {
            return;
        }
        captureFactionRelationChanges();
    }

    // ---- Phase 14 battle-outcome enrichment ----------------------------------------------------
    // Pure pass-through to whoever is observing battles (CoopBattleBridge). Deliberately no policy
    // here: the coop battle window is opened/closed by the bridge's own seams, and these callbacks
    // only supply a nicer outcome string than "UNKNOWN".

    /** Observer of the vanilla battle-result callbacks; wired to the Phase 14 battle bridge. */
    public interface BattleObserver {
        void onBattleOccurred(boolean playerWon);

        void onPlayerEngagement(String outcome);
    }

    private BattleObserver battleObserver;

    public void setBattleObserver(BattleObserver observer) {
        this.battleObserver = observer;
    }

    /**
     * Phase 21 session-stats tally hooks.
     *
     * <p>Four of the counters on the stats page are events this class already handles and already
     * de-duplicates: a market transaction, a mission claim the host accepted, a consumed salvageable,
     * a founded colony. The counters themselves live in the pump, so the replicator reports rather
     * than tallies, and each call below sits at the point where that event has already passed its
     * ledger. Null sink = no stats, which is what every existing test gets.
     */
    public interface StatsSink {
        /** One market transaction; {@code netCredits} is signed (a purchase is negative). */
        void onTrade(String playerId, String marketId, long netCredits);

        /** One mission claim the host's arbiter accepted. */
        void onMissionClaimed(String playerId);

        /** One consumed salvageable, past the world-delta ledger. */
        void onSalvageConsumed();

        /** One colony founded, past the colony ledger. */
        void onColonyFounded(String playerId);
    }

    private StatsSink statsSink;

    public void setStatsSink(StatsSink sink) {
        this.statsSink = sink;
    }

    /** Runs a stats hook when one is installed, swallowing whatever it throws. */
    private void tally(java.util.function.Consumer<StatsSink> hook) {
        StatsSink sink = statsSink;
        if (sink == null) {
            return;
        }
        try {
            hook.accept(sink);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop session stats hook failed", ex);
        }
    }

    @Override
    public void onBattleOccurred(boolean playerWon) {
        if (battleObserver != null) {
            battleObserver.onBattleOccurred(playerWon);
        }
    }

    @Override
    public void onPlayerEngagement(boolean playerWon, boolean playerOutBeforeEnd) {
        if (battleObserver == null) {
            return;
        }
        battleObserver.onPlayerEngagement(
                playerOutBeforeEnd ? "DISENGAGED" : (playerWon ? "WIN" : "LOSS"));
    }

    private void captureFactionRelationChanges() {
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            FactionAPI playerFaction = sector.getPlayerFaction();
            String playerFactionId = playerFaction == null ? null : playerFaction.getId();
            List<FactionAPI> factions = sector.getAllFactions();
            for (int i = 0; i < factions.size(); i++) {
                FactionAPI a = factions.get(i);
                if (playerFactionId != null && playerFactionId.equals(a.getId())) {
                    continue; // player standings ride REP_DELTA, not FACTION_REL_DELTA
                }
                for (int j = i + 1; j < factions.size(); j++) {
                    FactionAPI b = factions.get(j);
                    if (playerFactionId != null && playerFactionId.equals(b.getId())) {
                        continue;
                    }
                    float current = a.getRelationship(b.getId());
                    boolean known = factionRelations.isKnown(a.getId(), b.getId());
                    if (!known || factionRelations.relationship(a.getId(), b.getId()) != current) {
                        factionRelations.applyResult(a.getId(), b.getId(), current);
                        if (factionRelationsSeeded) {
                            send(CoopMessages.factionRelDelta(session.sessionId(), service.nextSeq(), now(),
                                    a.getId(), b.getId(), current));
                        }
                    }
                }
            }
            factionRelationsSeeded = true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to capture faction relation changes", ex);
        }
    }

    private void applyFactionRelDelta(CoopMessages.Message message) {
        if (!isGuest() || !isActive() || message.senderId() == null
                || !Objects.equals(session.remotePlayerId(), message.senderId())
                || !Objects.equals(session.sessionId(), message.sessionId())) return;
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String factionA = payload.requiredString("factionA");
        String factionB = payload.requiredString("factionB");
        float resulting = payload.requiredFloat("resultingValue");
        if (factionA.equals(factionB) || !CoopFactionRelations.validStanding(resulting)
                || !factionRelations.newerThan(factionA, factionB, message.seq())) return;
        var sector = Global.getSector();
        var player = sector == null ? null : sector.getPlayerFaction();
        if (player == null || player.getId().equals(factionA) || player.getId().equals(factionB)) return;
        var a = sector.getFaction(factionA);
        var b = sector.getFaction(factionB);
        if (a == null || b == null) return;
        replayGuard.begin();
        try {
            a.setRelationship(factionB, resulting);
            factionRelations.recordResult(factionA, factionB, resulting, message.seq());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply FACTION_REL_DELTA", ex);
        } finally {
            replayGuard.end();
        }
        CoopLog.info(CoopCampaignReplicator.class, "Coop applied FACTION_REL_DELTA " + factionA + "/"
                + factionB + " -> " + resulting);
    }

    // ---- Mission/bar pool + claims ------------------------------------------------------------

    @Override
    public void onPlayerOpenedMarket(MarketAPI market, boolean cargoUpdated) { marketRuntime.onPlayerOpenedMarket(market,cargoUpdated); }

    @Override
    public void onPlayerClosedMarket(MarketAPI market) { marketRuntime.onPlayerClosedMarket(market); }

    /** Observer of the vanilla market-close callback; wired to the Phase 18 reject bookkeeping. */
    public interface MarketCloseObserver {
        /**
         * @param entityId the market's primary entity id (the id the interaction gate claims), or
         *                 null when the market has no primary entity.
         * @param marketId the market's own id.
         */
        void onMarketClosed(String entityId, String marketId);
    }


    public void setMarketCloseObserver(MarketCloseObserver observer) {
        marketRuntime.setMarketCloseObserver(observer == null ? null : observer::onMarketClosed);
    }

    // ---- Phase 20 M6: market open-snapshot gate ------------------------------------------------


    /** Test/bridge seam: the pure gate state behind {@link #tickMarketSyncGate()}. */
    public CoopMarketSyncGate marketSyncGate() {
        return marketRuntime.gate();
    }


    public void setMarketAccessCheck(java.util.function.Predicate<MarketAPI> check) { marketRuntime.setMarketAccessCheck(check); }


    public void tickMarketSyncGate() { marketRuntime.tickMarketSyncGate(); }


    /**
     * Soft threshold at which an outbound {@code MARKET_SNAPSHOT} is loud about its size. Mirrors
     * {@code CoopNetService.WARN_FRAME_BYTES}; the transport warns once per message <em>type</em>,
     * which for a per-market snapshot is one warning for the whole session.
     */
    static final int SNAPSHOT_WARN_BYTES = CoopCampaignMarketRuntime.SNAPSHOT_WARN_BYTES;

    /**
     * Hard cap, mirroring {@code CoopNetService.MAX_FRAME_BYTES}. Mirrored rather than referenced
     * because both transport constants are package-private to {@code coop.net} and this class must
     * not widen them; if that cap is ever changed, change this one with it. Past this the transport
     * drops the frame with a
     * WARN and continues, and nothing above it learns the snapshot never went — the guest's gate
     * then times out, its locker keeps whatever it had, and the two engines diverge silently.
     *
     * <p><b>No chunking (accepted limitation).</b> Splitting a submarket's listings across frames is
     * a protocol change; this build refuses the send instead and tells the host's player, so the
     * divergence is visible rather than silent. A locker that big is unreachable in ordinary play:
     * a fully specified capital hull encodes to a few KB, so the cap is thousands of hulls.
     */
    static final int SNAPSHOT_MAX_BYTES = CoopCampaignMarketRuntime.SNAPSHOT_MAX_BYTES;


    /**
     * Broadcast a captured mission/bar pool (host), along with the {@code BarEventManager} seed the
     * guest needs to shuffle it into the same shown subset ({@code 0} = not carrying one).
     */
    public void broadcastMissionPool(String marketId, List<CoopMissionBoardSync.Entry> entries, long barSeed) {
        if (!isHost() || !isActive()) {
            return;
        }
        barSession.board().applySnapshot(entries);
        send(CoopMessages.missionPoolSnapshot(session.sessionId(), service.nextSeq(), now(),
                marketId, CoopMissionBoardSync.encodePool(entries), barSeed));
    }

    /**
     * Forgets that the bar pool was already broadcast, so {@link #tickBarPool()} sends it again on
     * its next poll even though nothing about the pool changed (net-fix-7).
     *
     * <p>Called when the transport's outbound queue cap discarded a {@code MISSION_POOL_SNAPSHOT}.
     * The cap treats snapshots as safe to drop because a newer one follows, which is exactly what
     * {@link CoopBarPoolCapture#markChanged} guarantees will <em>not</em> happen: the signature is
     * unchanged, so the watcher sends nothing and the guest keeps rendering a bar the host no longer
     * has. The poll timer is cleared too, so the resend is one frame away rather than one poll
     * interval.
     */
    public void forceResendMissionPool() {
        barSession.forceResendPool();
    }

    /**
     * Pulls the next player-reputation snapshot forward to the next tick (net-fix-7), for the same
     * reason as {@link #forceResendMissionPool()}. This one is on a timer rather than a content hash,
     * so it heals on its own — but {@code PLAYER_REP_SYNC_INTERVAL_MILLIS} of guest-side standings
     * drift is long enough to be visible in a dialog, and clearing a timestamp costs nothing.
     */
    public void forceResendPlayerRepSnapshot() {
        lastPlayerRepSyncMillis = 0L;
    }

    /**
     * Phase 12c host bar-pool watcher: poll the global portside pool, and on any membership, seed,
     * pin or <em>order</em> change push the whole ordered list to the guest.
     *
     * <p>Push, not request/response. The pool is sector-global rather than per-market, so there is
     * nothing to fetch on market open, and a player who clicks the bar option the same frame they
     * dock would beat a round trip anyway. The poll is cheap: a walk of a list that holds a handful of
     * events, reading one field each.
     */
    public void tickBarPool() {
        if (!isHost() || !isActive()) {
            return;
        }
        long nowMillis = now();
        if (!barSession.poolPollDue(nowMillis, BAR_POOL_POLL_INTERVAL_MILLIS)) return;
        List<CoopMissionBoardSync.Entry> entries = barSession.capture().capture();
        // Null means "could not read the pool", which is not the same as "the pool is empty" — an
        // empty snapshot tells the guest to clear its bar, so it must only ever be a real reading.
        if (entries == null) {
            return;
        }
        // The manager seed rides with the pool: it is what BarCMD shuffles the pool with, so sending
        // one without the other still shows the two players different bars. It is part of the change
        // test for the same reason — vanilla re-rolls it on a timer of its own, and a re-roll over an
        // unchanged pool is still a divergence.
        Long barSeed = CoopBarSync.hostSeed();
        long seedValue = barSeed == null ? 0L : barSeed;
        if (!barSession.capture().markChanged(entries, seedValue)) {
            return;
        }
        broadcastMissionPool(BAR_POOL_MARKET_ID, entries, seedValue);
        CoopLog.info(CoopCampaignReplicator.class, "Coop MISSION_POOL_SNAPSHOT bar offers="
                + entries.size() + " barSeed=" + (barSeed == null ? "unreadable" : barSeed));
    }

    public void tickHostBountySync(){if(!isHost()||!isActive())return;var sector=Global.getSector();if(sector==null||sector.getIntelManager()==null)return;long now=now();if(!barSession.bountyPollDue(now))return;
        try{var descriptions=CoopHostBountySync.capture(sector);
            CoopHostBountySync.reconcileHost(sector,descriptions);
            String rows=CoopHostBountySync.encode(descriptions);var body=new org.json.JSONObject().put("hostBounties",rows).toString();send(new CoopMessages.Message(CoopMessages.Type.MISSION_POOL_SNAPSHOT,session.sessionId(),service.nextSeq(),now,body));}
        catch(Exception|LinkageError ex){CoopLog.warn(CoopCampaignReplicator.class,"Coop host bounty snapshot failed",ex);}
    }
    private void applyMissionPool(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String hostBounties=payload.optionalString("hostBounties","");
        if(!hostBounties.isEmpty()){if(!message.senderId().equals(session.remotePlayerId()))return;CoopHostBountySync.reconcile(Global.getSector(),CoopHostBountySync.decode(hostBounties));return;}
        List<CoopMissionBoardSync.Entry> entries = CoopMissionBoardSync.decodePool(
                payload.requiredString("pool"));
        barSession.board().applySnapshot(entries);
        CoopLog.info(CoopCampaignReplicator.class, "Coop applied MISSION_POOL_SNAPSHOT entries=" + entries.size());
        long barSeed = payload.requiredLong("barSeed");
        if (barSeed != 0L) {
            CoopBarSync.applySeed(barSeed);
        }
        // Bar offers are the one pool source that has a live engine counterpart to rebuild; contact
        // and bounty entries stay per-player by design and are model-only here. visibleEntriesFor
        // plus the injector's own claimed-entry filter keep a claimed offer out of the rebuilt pool,
        // but only because something now raises those claims: until 2026-09-04 nothing ever sent a
        // MISSION_CLAIM_REQUEST, claimsByMissionId stayed empty for the whole session, and this
        // filter was a no-op that let both players accept the same offer. The arbitration lives in
        // the host's arbitrate(); the trigger that feeds it is tickBarAcceptance().
        String playerId = session.localPlayerId();
        List<CoopMissionBoardSync.Entry> offers = playerId == null || playerId.trim().isEmpty()
                ? barSession.board().pool()
                : barSession.board().visibleEntriesFor(playerId);
        // Drain any pending local acceptance before the rebuild, then re-baseline after it: the
        // rebuild removes and re-adds pool events wholesale, and every one of those removals would
        // otherwise read as the player having accepted it.
        barSession.rebuildOffers(offers, this::tickBarAcceptance);
    }

    /**
     * Phase 12 first-come trigger: raise a claim for every bar offer the local player just accepted.
     *
     * <p>Cheap enough to run every frame — {@link CoopBarAcceptanceWatcher} compares id sets and only
     * touches the engine for an id that actually vanished. Runs on both roles: the host arbitrates
     * its own acceptance locally, the guest asks.
     */
    public void tickBarAcceptance() {
        if (!isActive()) {
            return;
        }
        List<String> accepted = barSession.acceptance().poll();
        for (String missionId : accepted) {
            if (isHost()) {
                if (hostClaimMissionLocally(missionId)) {
                    CoopLog.info(CoopCampaignReplicator.class,
                            "Coop mission claimed locally id=" + missionId);
                } else {
                    // The guest's request reached arbitrate() first. Rare (the host arbitrates its
                    // own acceptance in-process) but possible across a WAN round trip.
                    rollbackMissionAcceptance(missionId, "host lost the race to " + partnerName());
                }
            } else if (isGuest()) {
                CoopLog.info(CoopCampaignReplicator.class, "Coop mission claim requested id=" + missionId);
                guestRequestMissionClaim(missionId);
            }
        }
    }

    private void hostHandleMissionClaim(CoopMessages.Message message) {
        if (!isHost() || !isActive()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String missionId = payload.requiredString("missionId");
        String playerId = payload.requiredString("playerId");
        if (!maySubmitMissionClaim(message, playerId)) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop ignored unready or foreign mission claim");
            return;
        }
        // Read before arbitrating: arbitrate() re-accepts the SAME player's repeat claim (it is
        // idempotent by design, so a resent request still gets an accept back), which means
        // accepted() alone is not a dedup. An unheld mission is.
        boolean freshClaim = barSession.board().claimHolder(missionId) == null;
        CoopMissionBoardSync.ClaimResult result = barSession.board().arbitrate(missionId, playerId);
        if (result.accepted()) {
            sendTo(message.senderId(), CoopMessages.missionClaimAccept(session.sessionId(),
                    service.nextSeq(), now(), missionId, playerId, result.hostSeq()));
            CoopLog.info(CoopCampaignReplicator.class, "Coop mission claim accepted missionId=" + missionId
                    + " playerId=" + playerId + " hostSeq=" + result.hostSeq());
            if (freshClaim && !playerId.equals(session.localPlayerId())) {
                // The offer is taken, so it must leave the host's own bar too. Filtering the guest's
                // snapshot is not enough: the host's engine pool is where the offers actually live,
                // and leaving it there let the host walk into the same bar and accept it a second
                // time. notifyWasInteractedWith is exactly the vanilla consume - it drops the event
                // from the pool and from active, and puts the creator on its accepted timeout.
                consumeLocalBarOffer(missionId);
            }
            if (freshClaim) {
                tally(sink -> sink.onMissionClaimed(playerId));
            }
        } else {
            sendTo(message.senderId(), CoopMessages.missionClaimReject(session.sessionId(),
                    service.nextSeq(), now(), missionId, result.rejectReason()));
            CoopLog.info(CoopCampaignReplicator.class, "Coop mission claim rejected missionId=" + missionId
                    + " requester=" + playerId + " " + result.rejectReason());
        }
    }

    /** The campaign session alone cannot authorize another guest's identity or seed lock. */
    private boolean maySubmitMissionClaim(CoopMessages.Message message, String playerId) {
        String sessionId = session.sessionId();
        String senderId = message.senderId();
        if (sessionId == null || !sessionId.equals(message.sessionId())
                || !playerId.equals(senderId)) {
            return false;
        }
        var peer = session.peerRegistry().find(senderId).orElse(null);
        return peer != null && peer.handshakeValidated() && peer.seedLocked()
                && sessionId.equals(peer.sessionId());
    }

    /** Host-local mission acceptance: arbitrate then broadcast the accept to the guest. */
    public boolean hostClaimMissionLocally(String missionId) {
        if (!isHost() || !isActive()) {
            return false;
        }
        boolean freshClaim = barSession.board().claimHolder(missionId) == null;
        CoopMissionBoardSync.ClaimResult result = barSession.board().arbitrate(missionId, session.localPlayerId());
        if (result.accepted()) {
            send(CoopMessages.missionClaimAccept(session.sessionId(), service.nextSeq(), now(),
                    missionId, session.localPlayerId(), result.hostSeq()));
            observeAcceptedMission(missionId);
            barSession.acceptance().dropRollbackHandle(missionId);
            // Same unheld-mission dedup as the remote path above: one tally per missionId, ever.
            if (freshClaim) {
                tally(sink -> sink.onMissionClaimed(session.localPlayerId()));
            }
        }
        return result.accepted();
    }

    /** Guest-local mission acceptance: request the claim from the host. */
    public void guestRequestMissionClaim(String missionId) {
        if (!isGuest() || !isActive()) {
            return;
        }
        send(CoopMessages.missionClaimRequest(session.sessionId(), service.nextSeq(), now(),
                missionId, session.localPlayerId()));
    }

    private void guestApplyMissionAccept(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopMissionClaim claim = new CoopMissionClaim(
                payload.requiredString("missionId"),
                payload.requiredString("playerId"),
                payload.requiredLong("hostSeq"));
        barSession.board().applyAccepted(claim);
        if(claim.acceptedByPlayerId().equals(session.localPlayerId()))observeAcceptedMission(claim.missionId());
        barSession.acceptance().dropRollbackHandle(claim.missionId());
        if (!claim.acceptedByPlayerId().equals(session.localPlayerId())) {
            // The host took it. Filtering the next snapshot is not enough on its own: the offer is
            // sitting in this client's live pool right now, and the guest could walk into the bar and
            // accept it before the host's pool even changes.
            consumeLocalBarOffer(claim.missionId());
        }
        CoopLog.info(CoopCampaignReplicator.class, "Coop mission claim accepted id="
                + claim.missionId() + " playerId=" + claim.acceptedByPlayerId());
    }

    private void guestApplyMissionReject(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String missionId = payload.requiredString("missionId");
        String reason = payload.requiredString("reason");
        CoopLog.warn(CoopCampaignReplicator.class, "Coop mission claim rejected id=" + missionId
                + " " + reason);
        rollbackMissionAcceptance(missionId, reason);
    }

    /**
     * Undo a locally accepted bar mission the host refused the claim for, and tell the player why.
     *
     * <p><b>Best effort, and the gap is real.</b> A {@code HubMissionBarEventWrapper} keeps the
     * {@code HubMission} it built, and that object is reachable through the event reference
     * {@link CoopBarAcceptanceWatcher} retained when it detected the acceptance - {@code BarCMD}
     * cannot have aborted it in the meantime, because {@code abortMissions} only walks events still
     * in the pool and an accepted one has left it. So the intel entry, the sector script and the
     * mission's own {@code Abortable} changes can all be undone through public API. What cannot:
     * anything {@code BaseHubMission.accept} handed over before the intel was added -
     * {@code cargoOnAccept} stacks are in the player's hold and stay there. Non-mission offers (the
     * historian, commodity and planetary-shield events) have no handle to undo at all; those are
     * already-consummated transactions, so the player keeps the goods and only gets the message.
     *
     * <p>The message is posted either way. A silent rollback failure would leave a player holding a
     * mission their partner also holds, with no idea why the two diverged.
     */
    private void rollbackMissionAcceptance(String missionId, String reason) {
        CoopLog.warn(CoopCampaignReplicator.class, "Coop mission rollback id=" + missionId
                + " reason=" + reason);
        PortsideBarEvent handle = barSession.acceptance().rollbackHandle(missionId);
        barSession.acceptance().dropRollbackHandle(missionId);
        boolean undone = false;
        try {
            if (handle instanceof HubMissionBarEventWrapper wrapper) {
                undone = undoAcceptedMission(wrapper.getMission());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Coop mission rollback id=" + missionId + " threw while undoing the mission", ex);
        }
        if (!undone) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop mission rollback id=" + missionId
                    + " could not be undone (no live mission handle); the local player keeps whatever"
                    + " the offer already gave them");
        }
        CoopFeed.post("联机：" + partnerName() + " 已先接受这项报价。你这边的重复接受操作已撤销。",
                coop.ui.CoopColors.negativeHighlight());
    }

    /** Removes an accepted mission's intel, script and setup changes. True when it was undone. */
    private boolean undoAcceptedMission(HubMission mission) {
        if (mission == null) {
            return false;
        }
        SectorAPI sector = Global.getSector();
        if (sector == null) {
            return false;
        }
        replayGuard.begin();
        try {
            mission.abort();
            if (mission instanceof IntelInfoPlugin intel && sector.getIntelManager() != null) {
                sector.getIntelManager().removeIntel(intel);
            }
            if (mission instanceof EveryFrameScript script) {
                sector.removeScript(script);
            }
            return true;
        } finally {
            replayGuard.end();
        }
    }

    /**
     * Consume one bar offer out of this client's own portside pool, the way vanilla does when it is
     * accepted. Used when the <em>other</em> player won the claim, so the offer cannot be taken twice.
     */
    private void consumeLocalBarOffer(String missionId) {
        if (missionId == null || missionId.trim().isEmpty()) {
            return;
        }
        String id = missionId.trim();
        try {
            PortsideBarData data = PortsideBarData.getInstance();
            if (data == null || data.getEvents() == null) {
                return;
            }
            for (PortsideBarEvent event : new ArrayList<>(data.getEvents())) {
                if (event == null || !id.equals(event.getBarEventId())) {
                    continue;
                }
                Runnable withdraw = CoopBarPoolInjector.onOfferRemoved(data, event);
                BarEventManager manager = BarEventManager.getInstance();
                if (manager != null) {
                    manager.notifyWasInteractedWith(event);
                } else {
                    data.removeEvent(event);
                }
                // Our own removal, so it must not come back as "the local player accepted it".
                barSession.acceptance().forget(id);
                withdraw.run();
                CoopLog.info(CoopCampaignReplicator.class,
                        "Coop consumed local bar offer id=" + id + " (claimed by the other player)");
                return;
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Coop could not consume local bar offer id=" + id, ex);
        }
    }

    /** The partner's display name for player-facing text, with a neutral fallback. */
    private String partnerName() {
        String name = session.remoteName();
        return name == null || name.trim().isEmpty() ? "你的联机伙伴" : name.trim();
    }

    // ---- Market contents + transactions -------------------------------------------------------
    //
    // Two ids run through every message in this section, and they are translated in exactly one
    // place each. Getting either direction wrong loses a ship, so both rules are stated here.
    //
    // 1. MARKET ID (CoopMarketIds, Phase 32 addition A). toWire on the way out (sendMarketTxn, the
    //    MARKET_OPEN send), toLocal on the way in (handleMarketOpen, receiveMarketTransaction,
    //    applyMarketSnapshot). Identity for every market whose id agrees across the two engines,
    //    which is all of them except a mirrored pirate / Luddic-Path base.
    //
    // 2. FLEET-MEMBER ID (CoopMemberIds, Phase 32). A hull listed in a shared inventory travels
    //    under c_<originPlayerId>_<originMemberId>, never under a raw genUID. Vanilla mints member
    //    ids from a per-sector counter that both engines draw from, so a raw id stamped into the
    //    other engine's object graph is an id that engine will itself mint later -- a scheduled
    //    collision in the one place where a collision means "withdraw ship A, get ship B".
    //      - capture (captureSubmarketStock, reportShipDeltas) stamps wireId(localPlayerId, id)
    //        into both the StockItem.itemId and the CoopShipDetail.memberId, and the stamp is
    //        idempotent so a hull round-tripping guest -> host -> guest keeps one stable name;
    //      - a rebuilt member on the receiving engine is setId()'d to that wire id, which cannot
    //        collide with a genUID (the c_ prefix is not hex);
    //      - the originating engine's real ship keeps its own local id, so every match against a
    //        local roster -- withdrawal by id, the storage reconcile, the duplicate-add guard --
    //        goes through CoopMemberIds.matchesLocal rather than String.equals.

    @Override
    public void onPlayerMarketTransaction(PlayerMarketTransaction transaction) { marketRuntime.onPlayerMarketTransaction(transaction); }


    /** One field of {@link CoopShipDetail} that differs between a stored hull and its listing. */
    record ShipFieldDiff(String field, String localValue, String incomingValue) {
        ShipFieldDiff {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(localValue, "localValue");
            Objects.requireNonNull(incomingValue, "incomingValue");
        }
    }

    static List<ShipFieldDiff> diffStoredHull(CoopShipDetail local, CoopShipDetail incoming) { return SHIP_DETAILS.diffStoredHull(local,incoming) .stream().map(d -> new ShipFieldDiff(d.field(), d.localValue(), d.incomingValue())).toList(); }


    // qty>0 withdraws from the shelf/locker; qty<=0 follows the original add path.


    // Specials retain their (id, nullable data) identity and ignore nonpositive quantities.


    // ---- Mothballed ship listings ---------------------------------------------------------------


    static void addBaseVariantToStorage(FleetDataAPI ships, CoopShipDetail detail) { SHIP_DETAILS.addBaseVariantToStorage(ships,detail); }

    static FleetMemberAPI createBaseMember(CoopShipDetail detail) { return SHIP_DETAILS.createBaseMember(detail); }


    static void applyShipDetail(FleetMemberAPI member, CoopShipDetail detail) { SHIP_DETAILS.applyShipDetail(member,detail); }


    // ---- World deltas (salvage / explore / construct / parley) --------------------------------

    /** Report a guest-driven world mutation up to the host (and let the host integrate it). */
    public void reportWorldDelta(CoopWorldDelta delta) {
        if (!isActive() || delta == null) {
            return;
        }
        send(CoopMessages.worldDelta(session.sessionId(), service.nextSeq(), now(),
                delta.entityId(), delta.kind().name(), delta.consumed(),
                delta.newStateJson(), delta.actingPlayerId()));
    }

    // ---- Phase 24 M1: colony raids + bombardments ----------------------------------------------

    @Override
    public boolean shouldCaptureRaidOutcome() {
        // The replay guard is load-bearing here, not defensive: applying a remote outcome re-drives
        // the same vanilla effects, and without the guard the applier's own listener would capture
        // them as a fresh act and bounce it back.
        return isActive() && !replayGuard.isReplaying();
    }

    @Override
    public String raidActingPlayerId() {
        return session.localPlayerId();
    }

    /**
     * Either player finished a raid or bombardment locally. Vanilla already applied it here, so this
     * only reports it; the ledger entry taken now is what makes the host's rebroadcast a no-op when
     * it comes back.
     */
    @Override
    public void onRaidOutcomeCaptured(CoopRaidOutcomeSync.Outcome outcome) {
        if (outcome == null || !isActive()) {
            return;
        }
        if (!raidLedger.apply(outcome)) {
            return;
        }
        send(CoopMessages.raidResult(session.sessionId(), service.nextSeq(), now(), outcome.encode()));
        CoopLog.info(CoopCampaignReplicator.class, "Coop captured RAID_RESULT " + outcome.kind()
                + " market=" + outcome.marketId() + " id=" + outcome.outcomeId()
                + " industries=" + outcome.industries().size()
                + " deficits=" + outcome.deficits().size() + " deciv=" + outcome.decivilized());
    }

    /**
     * <p><b>Why the deciv call lives here and not in {@link CoopRaidOutcomeSync}.</b> A saturation
     * bombardment that wipes a colony out is resolved entirely inside vanilla's {@code MarketCMD} on
     * whichever client ran the dialog — {@code DecivTracker.decivilize(market, true)} at
     * {@code MarketCMD.java:2638}, then {@code reportSaturationBombardmentFinished} at {@code :2652}.
     * On a <em>guest</em> that produces no {@code DECIV} world-delta at all (the deciv capture is
     * host-gated by design), so {@code RAID_RESULT} is the only report that leaves, and it has to be
     * self-sufficient: without this the host kept a colony the guest had already deleted and the
     * guest's next reconnect failed the world fingerprint. {@link CoopRaidOutcomeSync} stays
     * engine-free apart from the market writes it already owns, so the engine call belongs here.
     *
     * <p><b>Deliberately outside the replay guard.</b> {@code decivilizeMarket} is what makes the
     * host's own {@code ColonyDecivListener} fire, which is what broadcasts the normal host
     * {@code DECIV} delta onward — inert on the guest that already decivilized (its market is gone
     * from the economy), and the only thing that would reach a third client. The guard would swallow
     * that capture. It cannot echo back as a {@code RAID_RESULT} either: decivilizing fires no
     * hostile-act listener, and the raid ledger already holds this outcome.
     */
    private void handleRaidResult(CoopMessages.Message message) {
        CoopRaidOutcomeSync.Outcome outcome = CoopRaidOutcomeSync.decode(
                CoopMessages.requiredPayloadString(message, "outcome"));
        boolean firstApply = raidLedger.apply(outcome);
        if (firstApply) {
            replayGuard.begin();
            try {
                CoopRaidOutcomeSync.applyToEngine(outcome);
                if (isHost()) {
                    coop.career.NativeKantaOutcome.reconcile(Global.getSector(), message.senderId(), outcome);
                }
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply RAID_RESULT", ex);
            } finally {
                replayGuard.end();
            }
            if (outcome.decivilized()) {
                try {
                    decivilizeMarket(outcome.marketId(), true, "RAID_RESULT");
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopCampaignReplicator.class,
                            "Failed to decivilize for RAID_RESULT market=" + outcome.marketId(), ex);
                }
            }
        }
        // The host owns the canonical market: it integrates the guest's report and rebroadcasts so
        // both clients converge. The originator's ledger entry kills the echo.
        if (isHost() && isActive()) {
            send(CoopMessages.raidResult(session.sessionId(), service.nextSeq(), now(),
                    outcome.encode()));
        }
        CoopLog.info(CoopCampaignReplicator.class, "Coop RAID_RESULT " + outcome.kind() + " market="
                + outcome.marketId() + " id=" + outcome.outcomeId() + " firstApply=" + firstApply);
    }

    // ---- Phase 24 M2: colony lifecycle ---------------------------------------------------------

    @Override
    public boolean shouldCaptureColonyLifecycle() {
        // Same reasoning as shouldCaptureRaidOutcome: applying a remote COLONY_FOUNDED re-drives the
        // market mutations locally, and without the guard our own listener would report them as a
        // fresh colonization and bounce it back.
        return isActive() && !replayGuard.isReplaying();
    }

    @Override
    public String colonyActingPlayerId() {
        return session.localPlayerId();
    }

    /**
     * Either player founded or abandoned a colony locally. Vanilla already did the work here, so this
     * only reports it; the ledger entry taken now is what makes the host's rebroadcast a no-op when it
     * comes back.
     */
    @Override
    public void onColonyLifecycleCaptured(CoopColonySync.Event event) {
        if (event == null || !isActive()) {
            return;
        }
        if (!colonySession.lifecycleLedger().apply(event)) {
            return;
        }
        if (event.kind() == CoopColonySync.Kind.FOUNDED) {
            // Phase 21 stats. Dedup guarantee: the colonySession.lifecycleLedger().apply() above is the same gate that
            // stops the host's rebroadcast echoing back into this method, so one founding counts once
            // whichever client did it.
            tally(sink -> sink.onColonyFounded(session.localPlayerId()));
        }
        CoopColonyManagement.State management = null;
        if (event.kind() == CoopColonySync.Kind.FOUNDED) {
            MarketAPI market = marketRuntime.inventory().findMarket(event.marketId());
            if (market == null || market.getPrimaryEntity() == null
                    || !event.planetId().equals(market.getPrimaryEntity().getId())) {
                throw new IllegalStateException("Captured colony has no exact native market: " + event.planetId());
            }
            management = CoopColonyManagement.capture("lifecycle:" + event.eventId(), event.actingPlayerId(), market);
        }
        colonyRecovery().onLocal(new coop.colony.CoopColonyRecovery.Snapshot(event, management));
        CoopLog.info(CoopCampaignReplicator.class, "Coop captured COLONY_" + event.kind()
                + " planet=" + event.planetId() + " market=" + event.marketId()
                + " id=" + event.eventId() + " name=" + event.name() + " size=" + event.size()
                + " industries=" + event.industries().size());
    }

    /**
     * Per-frame drain of pending colonizations. Founding is snapshotted one frame after vanilla
     * reports it, so the colony is definitely finished before it is read — see
     * {@link CoopColonySync.ColonizationCapture}.
     */
    public void tickColonyLifecycle() {
        // Drain real native actions first so the initial scan cannot misclassify them as legacy.
        if (colonySession.lifecycleCapture() != null && isActive()) {
            try { colonySession.lifecycleCapture().drainPending(); }
            catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class, "Failed to drain coop colonizations", ex);
            }
        }
        // Incoming pending applies must progress even if native listener registration failed.
        try { colonyRecovery().tick(); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to reconcile coop colonies", ex);
        }
    }

    private void handleColonyLifecycle(CoopMessages.Message message) {
        colonyRecovery().handle(message);
    }

    // ---- Phase 24 M3: colony management --------------------------------------------------------

    /**
     * The local player left a colony screen. Ships the whole post-close management state when it
     * differs from the open-time baseline, and nothing at all when it does not — which is the common
     * case, because a player docks at their own colony to trade far more often than to build.
     */
    private void reportColonyMgmtOnClose(MarketAPI market) {
        sendColonyMgmt(colonySession.managementDiff().onClosed(session.localPlayerId(), market), "close");
    }

    /**
     * Phase 24 M3 change poll: the primary management capture.
     *
     * <p>Runs on every client, not just the host: either player can edit either colony (the two shared
     * a faction), and the channel has always been bidirectional. Divergence is not a risk here because
     * the payload is absolute and the {@link CoopColonyManagement.Poll} only speaks when the local
     * content actually moved off what the peer last confirmed.
     */
    public void tickColonyManagement() {
        if (!isActive()) {
            return;
        }
        long nowMillis = now();
        colonyGovernance.tick(Global.getSector(), nowMillis);
        if (!colonySession.managementPollDue(nowMillis, COLONY_MGMT_POLL_INTERVAL_MILLIS)) return;
        try {
            // Before the capture, not after: a retry that succeeds marks the market synced, so the
            // poll below sees a market that is in step rather than one still suppressed.
            retryPendingColonyMgmtApplies();
            for (CoopColonyManagement.State state
                    : colonySession.managementPoll().poll(session.localPlayerId(), playerColonies(), isHost())) {
                sendColonyMgmt(state, "poll");
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to poll colony management state", ex);
        }
    }

    /**
     * Re-drives the inbound reports whose apply failed. The case this pays for is a market caught
     * mid-teardown or mid-registration: a second or two later the same absolute state applies
     * cleanly. When the budget runs out the report is abandoned but the market stays suppressed --
     * the state this engine kept is no less stale for the retries having stopped.
     */
    private void retryPendingColonyMgmtApplies() {
        for (CoopColonyManagement.State pending : colonySession.managementPoll().pendingApplyRetries()) {
            if (applyColonyMgmt(pending)) {
                colonySession.managementPoll().markSynced(pending);
                CoopLog.info(CoopCampaignReplicator.class, "Coop COLONY_MGMT apply retry SUCCEEDED"
                        + " market=" + pending.marketId() + " id=" + pending.reportId());
            } else if (!colonySession.managementPoll().canRetryPendingApply(pending.marketId())) {
                CoopLog.warn(CoopCampaignReplicator.class, "Coop COLONY_MGMT apply GAVE UP after "
                        + CoopColonyManagement.PENDING_APPLY_ATTEMPTS + " attempts market="
                        + pending.marketId() + " id=" + pending.reportId()
                        + "; stale state stays suppressed");
            }
        }
    }

    /**
     * Every player-owned colony on the local engine. Hyperspace is excluded for the same reason the
     * orbit and skeleton scans exclude it: nothing colonizable lives there, and a market that somehow
     * reports it is not a colony either engine can reconcile.
     */
    private List<MarketAPI> playerColonies() {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getEconomy() == null) {
            return List.of();
        }
        List<MarketAPI> colonies = new ArrayList<>();
        for (MarketAPI market : sector.getEconomy().getMarketsCopy()) {
            if (market == null || !market.isInEconomy() || !market.isPlayerOwned()
                    || market.isPlanetConditionMarketOnly()) {
                continue;
            }
            LocationAPI location = market.getContainingLocation();
            if (location == null || location.isHyperspace()) {
                continue;
            }
            colonies.add(market);
        }
        return colonies;
    }

    /**
     * One inbound report into the local engine, through the seam. Returns false when the engine kept
     * state the report replaced -- a thrown apply counts, because a report that blew up halfway is
     * exactly the case the caller must not record as synced.
     */
    private boolean applyColonyMgmt(CoopColonyManagement.State state) {
        if (colonyRecoveryBlocksMarket(state.marketId())) return false;
        replayGuard.begin();
        try {
            return colonySession.applyManagement(state);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply COLONY_MGMT", ex);
            return false;
        } finally {
            replayGuard.end();
        }
    }

    /**
     * The single outbound path for both capture routes, so the ledger entry that kills the host's echo
     * and the known-synced hash that stops the poll re-sending are always taken together.
     */
    private void sendColonyMgmt(CoopColonyManagement.State state, String source) {
        if (state == null || !isActive()) {
            return;
        }
        if (colonyRecoveryBlocksMarket(state.marketId())) return;
        // The ledger entry taken now is what makes the host's rebroadcast a no-op when it comes back.
        if (!colonySession.managementLedger().apply(state)) {
            return;
        }
        colonySession.managementPoll().markSynced(state);
        send(CoopMessages.colonyMgmt(session.sessionId(), service.nextSeq(), now(), state.encode()));
        CoopLog.info(CoopCampaignReplicator.class, "Coop captured COLONY_MGMT market="
                + state.marketId() + " id=" + state.reportId() + " via=" + source
                + " industries=" + state.industries().size() + " queue=" + state.queue().size()
                + " freePort=" + state.freePort());
    }

    private void handleColonyMgmt(CoopMessages.Message message) {
        CoopColonyManagement.State state = CoopColonyManagement.decode(
                CoopMessages.requiredPayloadString(message, "mgmt"));
        if (colonyRecoveryBlocksMarket(state.marketId())) return;
        boolean firstApply = colonySession.managementLedger().apply(state);
        if (firstApply) {
            if (applyColonyMgmt(state)) {
                // Only now is this state what both engines hold. Marking it synced is what stops both
                // polls re-reporting an engine-driven transition that fired on both engines at once,
                // forever.
                colonySession.managementPoll().markSynced(state);
            } else {
                // The engine kept the state the peer has already moved off. Marking that synced would
                // make the next poll tick report it as a fresh change and roll their edit back, so the
                // market is suppressed until the apply lands or the engine gets there by itself.
                colonySession.managementPoll().markPendingApply(state);
                CoopLog.warn(CoopCampaignReplicator.class, "Coop COLONY_MGMT apply FAILED market="
                        + state.marketId() + " id=" + state.reportId()
                        + "; suppressing stale re-report");
            }
        }
        // A duplicate changes nothing: whatever the first delivery decided -- synced or suppressed --
        // is still the truth, and re-marking it synced here would quietly undo a suppression.
        // The host owns the canonical market: it integrates the guest's report and rebroadcasts so
        // both clients converge. The originator's ledger entry kills the echo.
        if (isHost() && isActive()) {
            send(CoopMessages.colonyMgmt(session.sessionId(), service.nextSeq(), now(), state.encode()));
        }
        CoopLog.info(CoopCampaignReplicator.class, "Coop COLONY_MGMT market=" + state.marketId()
                + " id=" + state.reportId() + " firstApply=" + firstApply);
    }

    // ---- Phase 24 M3: colony income ------------------------------------------------------------

    @Override
    public boolean shouldSplitColonyIncome() {
        return isActive() && !replayGuard.isReplaying();
    }

    /**
     * A month ended locally. Both engines run the same replicated colonies and each has just paid its
     * own player the whole colony net, so each deducts the half it does not keep — no credits cross
     * the wire. See {@link CoopColonyIncome} for why a transfer would pay 150%.
     */
    @Override
    public void onColonyMonthEnd(CoopColonyIncome.MonthTotals totals) {
        if (totals == null || !isActive()) {
            return;
        }
        CoopRewardSplitter.Split split = CoopRewardSplitter.splitCredits(totals.net());
        if (split.total() != 0L) {
            long deducted = CoopColonyIncome.deductFromLocalPlayer(split.remoteShare());
            queueIncomeBanner(CoopColonyIncome.splitBanner(split));
            CoopLog.info(CoopCampaignReplicator.class, "Coop colony income split total="
                    + split.total() + " kept=" + split.localShare() + " deducted=" + deducted
                    + " colonies=" + totals.colonyCount());
        } else if (!totals.isSilent()) {
            // Colonies exist but broke even. Nothing to move and nothing worth a banner for.
            CoopLog.info(CoopCampaignReplicator.class,
                    "Coop colony month ended at break-even across " + totals.colonyCount() + " colonies");
        }
        if (isHost()) {
            send(CoopMessages.colonyIncome(session.sessionId(), service.nextSeq(), now(),
                    totals.net(), totals.colonyCount()));
        } else {
            colonySession.localIncome(totals);
            maybeLogColonyIncomeDrift();
        }
    }

    /**
     * Host&rarr;guest canonical figure, used for one thing: a drift line. Correcting from it would
     * mean transferring credits, which is the design the local-half model replaces.
     */
    private void handleColonyIncome(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        colonySession.hostIncomeNet(payload.requiredFloat("netCredits"));
        colonySession.hostIncomeCount(payload.requiredLong("colonyCount"));
        maybeLogColonyIncomeDrift();
    }

    /**
     * The two halves of the comparison arrive in either order — the guest's own economy stepper and
     * the host's message are not sequenced against each other — so the line is logged once both are
     * in hand, and both are then cleared so the next month starts fresh.
     */
    private void maybeLogColonyIncomeDrift() { colonySession.logIncomeDriftIfReady(); }

    private void queueIncomeBanner(String text) { colonySession.queueIncomeBanner(text); }

    /** No sector or UI lookup is performed while the deferred banner queue is empty. */
    public void tickColonyIncome() {
        colonySession.flushIncomeBanners(() -> {
            SectorAPI sector = Global.getSector();
            return sector == null ? null : sector.getCampaignUI();
        });
    }

    // ---- Phase 24 M3: expedition warnings ------------------------------------------------------

    /**
     * Host: scan for threats aimed at player colonies and broadcast the set on change. Guest:
     * re-reconcile its mirrored warning intel on a slow tick, which also refreshes each entry's
     * staleness timer.
     */
    public void tickExpeditionWarnings() {
        if (!isActive() || !service.isConnected()) {
            return;
        }
        try {
            if (isHost()) {
                tickExpeditionWarningHost();
            } else if (isGuest()) {
                tickExpeditionWarningGuest();
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to sync coop expedition warnings", ex);
        }
    }

    private void tickExpeditionWarningHost() {
        long nowMillis = now();
        if (!colonySession.warningHostPollDue(nowMillis, CoopExpeditionWarningSync.HOST_POLL_INTERVAL_MILLIS)) return;
        List<CoopExpeditionWarning> warnings = CoopExpeditionWarningSync.captureHostWarnings();
        if (warnings == null) {
            // "No reading this poll", not "no threats". Broadcasting the resulting empty set would
            // tell the guest to drop every warning it is showing.
            return;
        }
        String hash = CoopExpeditionWarning.setHash(warnings);
        if (!colonySession.warningHashChanged(hash)) return;
        send(CoopMessages.expeditionWarning(session.sessionId(), service.nextSeq(), nowMillis,
                CoopExpeditionWarning.encodeSet(warnings)));
        CoopLog.info(CoopCampaignReplicator.class,
                "Coop sent EXPEDITION_WARNING warnings=" + warnings.size());
    }

    private void tickExpeditionWarningGuest() {
        if (!colonySession.warningsReceived()) {
            return;
        }
        long nowMillis = now();
        if (!colonySession.warningReconcileDue(nowMillis, CoopExpeditionWarningSync.GUEST_RECONCILE_INTERVAL_MILLIS)) return;
        IntelManagerAPI intel = intelManager(Global.getSector());
        if (intel == null) {
            return;
        }
        replayGuard.begin();
        try {
            CoopExpeditionWarningSync.Summary summary = CoopExpeditionWarningSync.apply(
                    new CoopExpeditionWarningSync.SectorWarningWorld(intel), colonySession.warnings());
            if (!summary.isNoOp()) {
                CoopLog.info(CoopCampaignReplicator.class,
                        "Coop reconciled expedition warnings " + summary);
            }
        } finally {
            replayGuard.end();
        }
    }

    /**
     * Stores an inbound set. Deliberately does not reconcile here: inbound dispatch runs early in the
     * pump frame, and the same session-start ordering trap Phase 13 hit with {@code BASE_SET} (a set
     * applied before the session edge, then wiped by the reset that followed) applies equally.
     */
    private void handleExpeditionWarning(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        colonySession.acceptWarnings(CoopExpeditionWarning.decodeSet(
                CoopMessages.requiredPayloadString(message, "warnings")));
        CoopLog.info(CoopCampaignReplicator.class,
                "Coop received EXPEDITION_WARNING warnings=" + colonySession.warnings().size());
    }

    /**
     * Session (re)start or teardown: forget the last-sent hash so the next host tick rebroadcasts the
     * full set, and let the guest reconcile immediately.
     *
     * <p>The guest's stored desired set deliberately survives this, for the reason Phase 13 recorded:
     * the host rebroadcasts on its own session edge, so a stale set is short-lived, but a wiped set is
     * unrecoverable until the host's hash happens to change.
     */
    private void resetExpeditionWarningStreams() {
        colonySession.resetWarningStreams();
    }

    private void clearMirroredExpeditionWarnings(SectorAPI sector) {
        try {
            IntelManagerAPI intel = intelManager(sector);
            if (intel == null) {
                return;
            }
            int cleared = new CoopExpeditionWarningSync.SectorWarningWorld(intel).clearAll();
            if (cleared > 0) {
                CoopLog.info(CoopCampaignReplicator.class,
                        "Coop cleared " + cleared + " mirrored expedition warnings on session end");
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Failed to clear mirrored coop expedition warnings", ex);
        }
    }

    private static IntelManagerAPI intelManager(SectorAPI sector) {
        SectorAPI resolved = sector == null ? Global.getSector() : sector;
        return resolved == null ? null : resolved.getIntelManager();
    }

    private void handleWorldDelta(CoopMessages.Message message) {
        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopWorldDelta delta = new CoopWorldDelta(
                payload.requiredString("entityId"),
                CoopWorldDelta.Kind.valueOf(payload.requiredString("kind")),
                Boolean.parseBoolean(payload.requiredString("consumed")),
                payload.requiredString("newStateJson"),
                payload.requiredString("actingPlayerId"));
        if (delta.kind() == CoopWorldDelta.Kind.DEFENDER_FINALIZED) {
            if (!isGuest() || delta.consumed() || !Objects.equals(session.remotePlayerId(), message.senderId())
                    || !Objects.equals(session.remotePlayerId(), delta.actingPlayerId()) || delta.newStateJson().length() > 4096
                    || pendingDefenderMarkers.size() >= 4096 && !pendingDefenderMarkers.containsKey(delta.entityId()))
                return;
            pendingDefenderMarkers.put(delta.entityId(), delta);
            return;
        }
        // Direction check, ahead of the ledger so a refused delta leaves no trace that would make a
        // later legitimate one look like a duplicate. Which kinds are host-only is CoopWorldDelta's
        // to say (DECIV and COMMISSION today), and the host is the only side that can enforce it —
        // a guest must still apply the host's.
        if (isHost() && delta.kind().hostOnly()) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop refused host-only WORLD_DELTA "
                    + delta.kind() + " entity=" + delta.entityId() + " from "
                    + delta.actingPlayerId() + ": that kind never travels guest->host");
            return;
        }
        boolean firstApply = worldLedger.apply(delta);
        if (firstApply) applyFirstWorldDelta(delta);
        // Drop the entity from the local salvage baseline so applying this remote consume isn't
        // re-detected by our own watcher next tick as a fresh local salvage.
        localWorld.forget(delta.entityId());
        // Host integrates the guest report into authoritative state and rebroadcasts so both clients
        // converge; idempotency on the ledger means the echo is a no-op on the originator.
        if (isHost() && isActive()) {
            send(CoopMessages.worldDelta(session.sessionId(), service.nextSeq(), now(),
                    delta.entityId(), delta.kind().name(), delta.consumed(),
                    delta.newStateJson(), delta.actingPlayerId()));
        }
        CoopLog.info(CoopCampaignReplicator.class, "Coop WORLD_DELTA " + delta.kind() + " entity="
                + delta.entityId() + " consumed=" + delta.consumed() + " firstApply=" + firstApply);
    }

    private void applyFirstWorldDelta(CoopWorldDelta delta) {
        // The immutable ledger decision gates both the tally and native replay. A failing stats
        // hook keeps its existing boundary; replay begins only after that hook has completed.
        if (delta.consumed()) tally(StatsSink::onSalvageConsumed);
        replayGuard.begin();
        try {
            applyWorldDeltaToEngine(delta);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply WORLD_DELTA", ex);
        } finally {
            replayGuard.end();
        }
    }

    private void applyWorldDeltaToEngine(CoopWorldDelta delta) {
        switch (delta.kind()) {
            case SPAWN -> applySpawnToEngine(delta);
            case DECIV -> applyDecivToEngine(delta);
            case OBJECTIVE_OWNERSHIP, GATE_ACTIVATED, SURVEY, RUINS_EXPLORED -> skeletonWrites.apply(delta);
            // Hidden-base market translation is shared with MARKET_*; the module owns its state.
            case STORAGE_UNLOCK -> marketRuntime.applyRemoteStorage(delta.entityId());
            // The host-only direction check in handleWorldDelta stays ahead of ledger mutation.
            case COMMISSION -> marketRuntime.applyRemoteCommission(delta.newStateJson());
            default -> applyConsumedWorldEntity(delta);
        }
    }

    private void applyConsumedWorldEntity(CoopWorldDelta delta) {
        if (!delta.consumed()) return;
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getHyperspace() == null) return;
        // Only a matching locally tracked identity may be removed; engine-id collisions stay inert.
        SectorEntityToken entity = findConsumeTarget(sector, delta.entityId());
        if (entity != null && entity.getContainingLocation() != null) {
            entity.getContainingLocation().removeEntity(entity);
        }
    }

    /**
     * The entity a {@code CONSUME} delta is allowed to remove, or null.
     *
     * <p>{@link #findEntityForDelta} resolves an engine id through {@code sector.getEntityById},
     * which answers for <em>anything</em> — a fleet, a planet, a station, a jump point. Engine ids
     * are only stable across clients for entities that came out of worldgen: everything the engine
     * mints at runtime (post-battle wrecks, debris fields, mission tokens) takes its id from that
     * client's own {@code CampaignEngine} counter, so the same id names different objects on the two
     * clients. Removing whatever answers to it deletes an unrelated object out of the authoritative
     * world, and the host's rebroadcast makes that permanent.
     *
     * <p>The guard is the symmetric check: the sender reported an id that <em>its</em>
     * {@link #consumeKeyIfTracked} produced, so a local target that does not produce the same id is
     * not the thing that was salvaged. That structurally excludes fleets (Phase 9 owns those),
     * planets and jump points, and it refuses an engine-id match that lands on a coop-replicated
     * mirror (which keys on its coop id, never its engine id).
     */
    private SectorEntityToken findConsumeTarget(SectorAPI sector, String entityId) {
        SectorEntityToken entity = findEntityForDelta(sector, entityId);
        if (entity == null) {
            return null;
        }
        if (!entityId.equals(consumeKeyIfTracked(entity))) {
            CoopLog.info(CoopCampaignReplicator.class, "Coop WORLD_DELTA CONSUME ignored: local"
                    + " entity " + entityId + " is not a consumable this client tracks (runtime-minted"
                    + " engine ids differ per client)");
            return null;
        }
        return entity;
    }

    // ---- Phase 13 skeleton mutations (DECIV / OBJECTIVE_OWNERSHIP / GATE_ACTIVATED) ------------

    /**
     * Host: a market decivilized. Captured through vanilla's own {@code ColonyDecivListener} rather
     * than a poll — the listener fires exactly once from inside {@code DecivTracker.decivilize}
     * (api_src {@code intel/deciv/DecivTracker.java:282}), whereas a poll would have to infer deciv
     * from a market leaving the economy, which also happens when a pirate base ends.
     */
    private void captureDeciv(MarketAPI market, boolean fullyDestroyed) {
        if (!isHost() || !isActive() || market == null || replayGuard.isReplaying()) {
            return;
        }
        try {
            // The campaign timestamp is what makes a second deciv on the same market id a distinct
            // payload; without it the ledger latched the first one for the whole session and a
            // colony re-founded on the same planet could never decivilize again on the guest. It is
            // deliberately the campaign clock and not a counter: a repeat fire of the *same* event
            // reads the same timestamp and is still deduped, exactly as before.
            CoopWorldDelta delta = new CoopWorldDelta(market.getId(), CoopWorldDelta.Kind.DECIV, false,
                    CoopSkeletonMutationWatcher.encodeDeciv(fullyDestroyed, campaignTimestamp()),
                    session.localPlayerId());
            if (worldLedger.apply(delta)) {
                reportWorldDelta(delta);
                CoopLog.info(CoopCampaignReplicator.class, "Coop captured DECIV market="
                        + market.getId() + " fullDestroy=" + fullyDestroyed);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to capture DECIV", ex);
        }
    }

    /**
     * Guest: reproduce the host's decivilization by calling the same public static routine the host's
     * tracker called ({@code DecivTracker.decivilize(market, fullDestroy, true)}, api_src
     * {@code intel/deciv/DecivTracker.java:189}). Re-deriving its twenty-odd steps by hand would be a
     * second implementation to keep in sync with every engine update; the vanilla call is exact.
     */
    private void applyDecivToEngine(CoopWorldDelta delta) {
        decivilizeMarket(delta.entityId(),
                CoopSkeletonMutationWatcher.decodeDecivFullDestroy(delta.newStateJson()), "DECIV");
    }

    /**
     * The one place this client ever calls {@code DecivTracker.decivilize} on a peer's behalf, so the
     * idempotence guard is identical no matter which delta asked for it — a {@code DECIV} from the
     * host, or a {@code RAID_RESULT} whose saturation bombardment wiped the colony out on the
     * originator ({@link #handleRaidResult}).
     *
     * <p>Vanilla's routine ends with {@code getEconomy().removeMarket(market)}, so "already done"
     * shows up as an unresolvable market id and the guard costs one lookup.
     *
     * @return {@code true} only when this call actually decivilized the market.
     */
    private boolean decivilizeMarket(String marketId, boolean fullDestroy, String source) {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getEconomy() == null || marketId == null) {
            return false;
        }
        MarketAPI market = sector.getEconomy().getMarket(marketId);
        CoopSkeletonMutationWatcher.DecivDecision decision = CoopSkeletonMutationWatcher.decideDeciv(
                market != null,
                market != null && market.hasCondition(Conditions.DECIVILIZED),
                market != null && market.getPrimaryEntity() != null);
        if (decision != CoopSkeletonMutationWatcher.DecivDecision.DECIVILIZE) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop deciv market=" + marketId + " via "
                    + source + " skipped: " + decision);
            return false;
        }
        DecivTracker.decivilize(market, fullDestroy, true);
        // Decivilization strips every submarket, storage included, and drops the market from the
        // economy. The coop unlock flag now names nothing; leaving it would grow the persistent-data
        // set and ship a phantom market id out again in the host's session-start baseline.
        if (CoopStorageUnlock.clearFlag(sector, marketId)) {
            CoopLog.info(CoopCampaignReplicator.class,
                    "Coop cleared storage unlock flag for decivilized market=" + marketId);
        }
        CoopLog.info(CoopCampaignReplicator.class, "Coop applied deciv market=" + marketId
                + " via " + source);
        return true;
    }

    /**
     * {@code Misc.hasRuins} without the {@code Misc} class dependency — the four condition ids are
     * compile-time constants ({@code util/Misc.java:5883-5889}).
     */
    private static boolean hasRuins(MarketAPI market) {
        return market.hasCondition(Conditions.RUINS_SCATTERED)
                || market.hasCondition(Conditions.RUINS_WIDESPREAD)
                || market.hasCondition(Conditions.RUINS_EXTENSIVE)
                || market.hasCondition(Conditions.RUINS_VAST);
    }

    /**
     * Slow poll for the skeleton mutations that have no usable capture event — campaign objective
     * ownership (the war sim's own listener is the sim we suppress guest-side), story gate activation
     * (no event at all), and since Phase 12c planet survey levels plus ruins exploration (four of the
     * five survey mutation paths fire no listener, and rules.csv sets {@code $ruinsExplored} directly).
     *
     * <p><b>Survey and ruins run on both roles</b> for the same reason objectives do: both players
     * survey, and the flip has to reach the other side either way. Apply is max-wins on the level's
     * ordinal, which makes the two independent polls converge no matter what order the deltas land in.
     *
     * <p><b>Objectives run on both roles</b> (Phase 12c, plan gap 3b). The guest can capture a comm
     * relay / nav buoy / sensor array through its own local interaction dialog — {@code
     * Objectives.control} runs entirely client-side — and before this the flip stayed guest-local
     * until the host's war sim happened to overwrite it. Reporting upward on the same
     * {@code WORLD_DELTA(OBJECTIVE_OWNERSHIP)} channel makes the guest's capture authoritative: the
     * host applies it in {@link CoopSkeletonNativeWrites} and rebroadcasts, and the ledger's
     * latest-wins payload dedup absorbs both the host's echo back to the guest and the guest's own
     * next poll (which sees the value it already recorded).
     *
     * <p><b>Gates run on both roles too.</b> They were host-only on the reasoning that the guest's
     * producers were suppressed sims, which is true of the war sim but not of the gate <em>scan</em>:
     * that is a plain rules.csv dialog option ({@code gateScanSel}) the guest runs locally, so a
     * guest scan never left the guest. Reversing the restriction is safe for the same two reasons
     * objectives are: every gate write is set-only and monotone
     * ({@link CoopSkeletonMutationWatcher#decideGate}), so the two polls converge rather than
     * oscillate; and {@link #handleWorldDelta} records the applied payload in the ledger, so the
     * applying side's own next poll reads back a value the ledger already holds and
     * {@link #emitSkeletonDelta} drops it. The host still owns the story flags — the guest cannot set
     * {@code $gatesActive} on its own — and it is the host&rarr;guest half of the same payload that
     * carries {@code $canScanGates}, which is what lets the guest be offered the scan at all.
     *
     * <p><b>Deciv stays host-only.</b> Its guest producer really is suppressed, and a guest-sourced
     * DECIV would delete a colony out of the authoritative world; {@link CoopWorldDelta.Kind#hostOnly}
     * refuses it on arrival.
     */
    private void tickSkeletonMutations() {
        if (!isActive()) {
            return;
        }
        long nowMillis = now();
        if (nowMillis - lastSkeletonPollMillis < SKELETON_POLL_INTERVAL_MILLIS) {
            return;
        }
        lastSkeletonPollMillis = nowMillis;
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            MemoryAPI sectorMemory = sector.getMemoryWithoutUpdate();
            boolean gatesActive = sectorMemory != null
                    && sectorMemory.getBoolean(GateEntityPlugin.GATES_ACTIVE);
            boolean canUseGates = sectorMemory != null
                    && sectorMemory.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES);
            boolean canScanGates = sectorMemory != null
                    && sectorMemory.getBoolean(GateEntityPlugin.CAN_SCAN_GATES);

            Map<String, String> objectiveOwners = new LinkedHashMap<>();
            Map<String, String> gateStates = new LinkedHashMap<>();
            Map<String, String> surveyLevels = new LinkedHashMap<>();
            Map<String, String> ruinsExplored = new LinkedHashMap<>();
            for (LocationAPI location : sector.getAllLocations()) {
                if (location == null) {
                    continue;
                }
                collectObjectiveOwners(location, objectiveOwners);
                collectSurveyState(location, surveyLevels, ruinsExplored);
                collectGateStates(location, gatesActive, canUseGates, canScanGates, gateStates);
            }
            emitSkeletonDeltas(CoopWorldDelta.Kind.OBJECTIVE_OWNERSHIP,
                    skeletonWatcher.diffObjectiveOwners(objectiveOwners));
            emitSkeletonDeltas(CoopWorldDelta.Kind.SURVEY,
                    skeletonWatcher.diffSurveyLevels(surveyLevels));
            emitSkeletonDeltas(CoopWorldDelta.Kind.RUINS_EXPLORED,
                    skeletonWatcher.diffRuinsExplored(ruinsExplored));
            emitSkeletonDeltas(CoopWorldDelta.Kind.GATE_ACTIVATED,
                    skeletonWatcher.diffGateStates(gateStates));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Skeleton mutation poll failed", ex);
        }
    }

    /**
     * Keys on the coop id for a player-built objective and on the engine id for a gen-time one, the
     * same rule {@link #consumeKeyIfTracked} uses. A built objective comes out of
     * {@code addCustomEntity(null, ...)}, so its engine id is minted per client and an ownership flip
     * reported under it could never resolve on the peer — which is exactly the
     * "OBJECTIVE_OWNERSHIP for unknown entity" warn this removes.
     */
    private void collectObjectiveOwners(LocationAPI location, Map<String, String> out) {
        List<SectorEntityToken> objectives = location.getEntitiesWithTag(Tags.OBJECTIVE);
        if (objectives == null) {
            return;
        }
        for (SectorEntityToken objective : objectives) {
            if (objective == null || objective.getId() == null || objective.getFaction() == null) {
                continue;
            }
            out.put(coopIdOrEngineId(objective), objective.getFaction().getId());
        }
    }

    /** The coop id a replicated entity was tagged with, or its engine id when it has none. */
    private static String coopIdOrEngineId(SectorEntityToken entity) {
        MemoryAPI memory = entity.getMemoryWithoutUpdate();
        Object coopId = memory == null ? null : memory.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG);
        if (coopId != null && !String.valueOf(coopId).isBlank()) {
            return String.valueOf(coopId);
        }
        return entity.getId();
    }

    private void collectGateStates(LocationAPI location, boolean gatesActive, boolean canUseGates,
                                   boolean canScanGates, Map<String, String> out) {
        List<SectorEntityToken> gates = location.getEntitiesWithTag(Tags.GATE);
        if (gates == null) {
            return;
        }
        for (SectorEntityToken gate : gates) {
            if (gate == null || gate.getId() == null) {
                continue;
            }
            out.put(gate.getId(), CoopSkeletonMutationWatcher.encodeGateState(
                    GateEntityPlugin.isScanned(gate), gatesActive, canUseGates, canScanGates));
        }
    }

    /**
     * Reads every non-star planet's survey level and, for the ones that have ruins, whether those
     * ruins have been salvaged. Both roles: either player can survey, and the survey-data special
     * item can raise the level of a planet light-years from the player who cracked the cache, so the
     * walk is sector-wide rather than scoped to the acting client's system.
     *
     * <p>Ruins-bearing planets are fed on every pass with their current {@code true}/{@code false}
     * value rather than only when explored — the watcher only reports a change to an entry it has
     * seen before, so a map that omits the unexplored planets would never notice one becoming
     * explored.
     */
    private void collectSurveyState(LocationAPI location, Map<String, String> surveyOut,
                                    Map<String, String> ruinsOut) {
        List<PlanetAPI> planets = location.getPlanets();
        if (planets == null) {
            return;
        }
        for (PlanetAPI planet : planets) {
            if (planet == null || planet.isStar() || planet.getId() == null) {
                continue;
            }
            MarketAPI market = planet.getMarket();
            if (market == null) {
                continue;
            }
            MarketAPI.SurveyLevel level = market.getSurveyLevel();
            if (level != null) {
                surveyOut.put(planet.getId(), level.name());
            }
            if (hasRuins(market)) {
                MemoryAPI memory = market.getMemoryWithoutUpdate();
                ruinsOut.put(planet.getId(), Boolean.toString(memory != null
                        && memory.getBoolean(CoopSkeletonMutationWatcher.RUINS_EXPLORED_FLAG)));
            }
        }
    }

    /**
     * Record this client's own capture in the ledger (so the peer's echo is inert) and send it. On
     * the host that is a broadcast; on the guest it is the upward report the host then integrates.
     */
    private void emitSkeletonDeltas(CoopWorldDelta.Kind kind,
                                    List<CoopSkeletonMutationWatcher.Flip> flips) {
        for (CoopSkeletonMutationWatcher.Flip flip : flips) {
            emitSkeletonDelta(kind, flip);
        }
    }

    private void emitSkeletonDelta(CoopWorldDelta.Kind kind, CoopSkeletonMutationWatcher.Flip flip) {
        if (emitWorldDelta(kind, flip.entityId(), flip.state())) {
            CoopLog.info(CoopCampaignReplicator.class, "Coop captured " + kind + " entity="
                    + flip.entityId() + " state=" + flip.state());
        }
    }

    /**
     * Records one of this engine's own non-consuming captures in the ledger and sends it, returning
     * whether the ledger accepted it as new. Recording before sending is what makes the peer's echo
     * inert on the originator; every poller-driven kind goes through here.
     */
    private boolean emitWorldDelta(CoopWorldDelta.Kind kind, String entityId, String payload) {
        CoopWorldDelta delta = new CoopWorldDelta(entityId, kind, false, payload,
                session.localPlayerId());
        if (!worldLedger.apply(delta)) {
            return false;
        }
        reportWorldDelta(delta);
        return true;
    }

    /**
     * Teardown: say loudly what the hidden-base hold queues never got to send, and empty them.
     *
     * <p>A pairing that never lands means the host destroyed the base, or the guest never
     * reconciled it, and the traffic parked behind it is now unsendable. It describes goods that
     * moved on this engine and did not move on the other, so it belongs in the log by name rather
     * than being dropped quietly.
     */
    private void reportUnflushedBaseTraffic() {
        marketRuntime.reportAndClearUnflushed();
    }

    /**
     * The same, for a <em>baseline</em>: records the ledger entry idempotently and sends regardless
     * of whether the ledger already held it (red-team P0-1).
     *
     * <p>A reconnect grace is not a teardown — {@code campaignReplicatorShouldBeActive()} keeps this
     * replicator alive across it — so the pollers kept running with no peer attached and
     * {@link #emitWorldDelta} kept burning ledger entries on sends that
     * {@code CoopNetService.send} dropped into an empty peer list. The resume's
     * {@link #rearmSessionBaselines()} re-arms the two pollers, but their first send would then be
     * <em>refused</em> by the ledger for exactly the deltas that were lost. Clearing the ledger
     * instead is not an option: it also holds the CONSUME set, and re-consuming a salvage entity is
     * a double-loot.
     */
    private void emitWorldDeltaBaseline(CoopWorldDelta.Kind kind, String entityId, String payload) {
        CoopWorldDelta delta = new CoopWorldDelta(entityId, kind, false, payload,
                session.localPlayerId());
        worldLedger.apply(delta);
        reportWorldDelta(delta);
    }

    /**
     * Re-arms the two once-per-session Phase 32 channels for a resume (red-team P0-1). Called from
     * the pump's forced full rebroadcast, alongside the NPC set, the base set and the roster.
     *
     * <p>Neither channel heals on its own. The storage-unlock baseline is taken once per session and
     * the commission's first poll is likewise once per session, so a fee paid or a commission signed
     * or ended while the peer was away simply never reached it: the guest's locker stayed shut for
     * the rest of the session (and it could be charged the fee a second time), and its
     * military-submarket access clause read the wrong answer until the host's next commission change.
     */
    public void rearmSessionBaselines() {
        defenderMarkersSent.clear();
        colonyGovernance.rearm();
        colonyRecovery().rearmBaselines();
        colonySession.managementPoll().armBaseline();
        barSession.rearmBountyPoll();
        marketRuntime.rearmStorageUnlock();
        marketRuntime.rearmCommission();
    }


    /** Vanilla colony-deciv hook; the only capture point for {@link CoopWorldDelta.Kind#DECIV}. */
    private final class DecivCapture implements ColonyDecivListener {
        @Override
        public void reportColonyAboutToBeDecivilized(MarketAPI market, boolean fullyDestroyed) {
            // No-op: the market still holds its pre-deciv state here, and the guest reproduces the
            // whole transition from the completed report below.
        }

        @Override
        public void reportColonyDecivilized(MarketAPI market, boolean fullyDestroyed) {
            captureDeciv(market, fullyDestroyed);
        }
    }

    /**
     * Per-frame salvage watcher: when a salvageable entity at the local player's location disappears
     * (salvaged/disassembled), report it as a CONSUME world-delta so the other client removes the
     * same entity. Deterministic worldgen means the entity id matches across both clients.
     */
    public void tickWorldDeltas() {
        if (!isActive()) return;
        tickDirectedCreditJournal();
        tickSkeletonMutations();
        // World mutations and market activity can happen across the hyperspace early return.
        marketRuntime.tickStorageUnlock();
        marketRuntime.tickCommission();
        if (!localWorld.beginScan(now())) return;

        tickDefenderMarkers();
        if (isHost()) resumeKantaOutcome();
        try {
            SectorAPI sector = Global.getSector();
            CampaignFleetAPI player = sector == null ? null : sector.getPlayerFleet();
            localWorld.scan(player == null ? null : player.getContainingLocation());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Salvage watcher failed", ex);
        }
    }

    private void tickDirectedCreditJournal() {
        var directed = creditTransfer.directed();
        if (directed == null) return;
        try {
            directed.tick();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop directed credit journal could not be advanced", ex);
        }
    }

    private static void resumeKantaOutcome() {
        try {
            coop.career.NativeKantaOutcome.resume(Global.getSector());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop could not resume Kanta's recorded outcome", ex);
        }
    }

    private final class WorldWatchPort implements CoopWorldChangeWatcher.Port {
        public String consumeKey(SectorEntityToken entity) { return consumeKeyIfTracked(entity); }
        public boolean isConstruction(SectorEntityToken entity) { return isReplicableConstruction(entity); }
        public String publishConstruction(SectorEntityToken entity, LocationAPI location) {
            return reportLocalConstruction(entity, location);
        }
        public void publishConsumption(String id) { reportLocalSalvageConsume(id); }
        public void enteredLocation(LocationAPI location) {
            if (CoopDebug.diagnosticsEnabled()) dumpOrbitDiagnostics(location);
        }
    }

    private void tickDefenderMarkers() {
        var sector = Global.getSector();
        if (sector == null) return;
        if (isHost()) {
            var bridge = coop.combat.CoopBattleBridge.active();
            CoopStockDerelictWake.resume(sector, target -> bridge != null && bridge.holdsCampaignTargetId(target));
            for (var row : CoopDefenderMarker.witnessed(sector).entrySet()) {
                if (defenderMarkersSent.contains(row.getKey())) continue;
                try {
                    if (!CoopDefenderMarker.finalized(sector, row.getKey(), row.getValue())) continue;
                    emitWorldDeltaBaseline(CoopWorldDelta.Kind.DEFENDER_FINALIZED, row.getKey(), row.getValue());
                    defenderMarkersSent.add(row.getKey());
                } catch (RuntimeException | LinkageError unreadable) { /* Await a readable native site. */ }
            }
        } else if (isGuest()) {
            pendingDefenderMarkers.values().removeIf(delta -> {
                if (worldLedger.isConsumed(delta.entityId())) return true;
                try { return CoopDefenderMarker.apply(sector, delta.entityId(), delta.newStateJson()); }
                catch (RuntimeException | LinkageError unreadable) { return false; }
            });
        }
    }

    /** The salvage watcher's timer gate (pure, unit-tested). First pass after a reset always runs. */
    static boolean shouldScanSalvage(long lastScanMillis, long nowMillis) {
        return CoopWorldChangeWatcher.shouldScan(lastScanMillis, nowMillis);
    }

    /**
     * Dormant diagnostic (off unless {@link CoopDebug#diagnosticsEnabled()}): dump the intrinsic
     * circular-orbit parameters of every orbiting entity in a location, sorted by id, so the host and
     * guest logs can be diffed line-for-line. {@code radius+period+angle} mismatch on the same id =
     * non-deterministic orbit (e.g. the fringe jump-point); matching geometry with a tiny angle delta
     * scaling with 1/period = clock drift. Logged once per system entry while enabled.
     */
    private void dumpOrbitDiagnostics(LocationAPI location) {
        try {
            List<SectorEntityToken> orbiting = new ArrayList<>();
            for (SectorEntityToken e : location.getAllEntities()) {
                if (e instanceof CampaignFleetAPI || e.getOrbit() == null) {
                    continue;
                }
                orbiting.add(e);
            }
            orbiting.sort((a, b) -> String.valueOf(a.getId()).compareTo(String.valueOf(b.getId())));
            CoopLog.info(CoopCampaignReplicator.class, "Coop orbit-dump BEGIN loc=" + location.getId()
                    + " name=" + location.getName() + " entities=" + orbiting.size()
                    + " role=" + service.role());
            for (SectorEntityToken e : orbiting) {
                CoopLog.info(CoopCampaignReplicator.class, String.format(
                        "Coop orbit-dump id=%s type=%s focus=%s r=%.1f ang=%.2f period=%.2f pos=(%.1f,%.1f)",
                        e.getId(), e.getCustomEntityType(),
                        e.getOrbitFocus() == null ? "-" : e.getOrbitFocus().getId(),
                        e.getCircularOrbitRadius(), e.getCircularOrbitAngle(), e.getCircularOrbitPeriod(),
                        e.getLocation().x, e.getLocation().y));
            }
            CoopLog.info(CoopCampaignReplicator.class, "Coop orbit-dump END loc=" + location.getId());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "orbit-dump failed", ex);
        }
    }

    /**
     * Host: ~1Hz, broadcast the current orbit angle of every orbiting body in the host player's
     * location, and in the guest's when that is a different system, so the guest can snap out
     * clock-drift in both.
     *
     * <p><b>Host-only was wrong, and it was measured wrong.</b> The old reasoning was that an orbit
     * desync is only visible when both players are in the same system. It is not. On 2026-09-13 with
     * the guest alone in Magec, the Magec Fringe Jump-point sat at (2709, 14537) on the guest and
     * (4671, -15566) on the host, and the Maxios Jump-point 484 su apart — so the guest "parked on
     * the jump point" was in open space as far as the host was concerned, and the host-positioned NPC
     * mirrors jumped in and out of nothing on the guest's map. Every host-authored position that
     * lands in the guest's system (fleet mirrors, encounters, anything keyed to a body) is wrong by
     * exactly that offset until the guest's own system is snapped.
     *
     * <p><b>Two locations were still not enough (S4-F, 2026-09-14).</b> The player locations are the
     * only ones that ever get reset, so every other system keeps its generated jump-point angles
     * forever. Planets are fine — their orbits are deterministic and both engines agree — but the
     * fringe jump-point's orbit is drawn non-deterministically: same focus, same radius, same period,
     * <em>different angle</em>. Magec's ({@code 19f}) sat at (2709, 14537) on the guest and
     * (4671, -15566) on the host, ~30k su apart on a 14.8k-su radius. A guest that jumps into a
     * system the host is not in therefore arrives next to its own stale copy of the in-system jump
     * point, and one second later the first snapshot for that system moves the jump point to the
     * host's angle, possibly to the far side of its orbit — the guest cannot leave the system it just
     * entered. So each tick also sends ONE extra snapshot for the next star system from a rotating
     * cursor ({@link #nextOrbitSweepSystem}), carrying that system's jump points and nothing else.
     *
     * <p>~100 systems in a vanilla sector means ~100 s to first-cover the whole map, after which
     * every jump point in it tracks the shared clock on its own: the reset carries focus, radius,
     * period <em>and</em> angle, so once the geometry matches, angle alone stays matched by the
     * clock reconciler. The periodic re-cover is the backstop for anything that is re-created or
     * re-orbited mid-session.
     *
     * <p><b>Cost stays bounded.</b> At most three snapshots per tick: the host's location, the
     * guest's when it differs, and one sweep system. The first two use the full
     * {@link #syncableOrbitBodies} filter; the sweep one uses the jump-point-only filter
     * ({@link #jumpPointOrbitBodies}), so it is a handful of entries rather than a system's worth,
     * and a system already sent as a player location this tick is skipped rather than sent twice.
     * The guest's location is read off {@link CoopGuestMirrorHandle#current()} — an O(1) field read,
     * null when no guest is paired or the mirror is not placed. The snapshots are separate
     * {@code ORBIT_SNAPSHOT} messages with their own {@code locationId} and the guest's
     * {@code applyOrbitSnapshot} is idempotent and location-keyed, so they land independently with
     * no keying change and no new message type.
     */
    public void tickOrbitSync() {
        if (!isHost() || !isActive()) {
            return;
        }
        long nowMillis = now();
        if (nowMillis - lastOrbitSyncMillis < ORBIT_SYNC_INTERVAL_MILLIS) {
            return;
        }
        lastOrbitSyncMillis = nowMillis;
        try {
            SectorAPI sector = Global.getSector();
            List<LocationAPI> locations = observerCapture.capture(sector).orbitLocations();
            boolean firstLocation = true;
            Set<String> sentThisTick = new HashSet<>();
            for (LocationAPI location : locations) {
                List<SectorEntityToken> bodies = syncableOrbitBodies(location);
                List<CoopOrbitSync.OrbitEntry> entries = orbitEntries(bodies);
                // The breakdown tracks a single body count across ticks, so only the first location
                // feeds it; two locations taking turns would report a change every tick and say
                // nothing about either.
                if (firstLocation) {
                    maybeDumpOrbitBreakdown(bodies);
                    firstLocation = false;
                }
                if (!entries.isEmpty()) {
                    sentThisTick.add(coop.seed.CoopWorldIdentityRegistry.locationKey(location));
                    send(CoopMessages.orbitSnapshot(session.sessionId(), service.nextSeq(), nowMillis,
                            coop.seed.CoopWorldIdentityRegistry.locationKey(location), CoopOrbitSync.encode(entries)));
                }
            }
            tickOrbitSweep(sector, nowMillis, sentThisTick);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Orbit sync capture failed", ex);
        }
    }

    /**
     * S4-F: the third and last snapshot of an orbit-sync tick — the next star system on the rotating
     * cursor, jump points only. See {@link #tickOrbitSync()} for why every system (not just the two
     * the players stand in) needs its jump-point orbits reset.
     *
     * <p>The cursor advances by exactly one system per tick whether or not anything was sent, so a
     * sector of N systems is fully covered in N ticks and the cost per tick is one filtered walk of
     * one system's jump-point list. A system already sent above as a player location is skipped: it
     * just received the full snapshot, which is a superset of this one.
     */
    private void tickOrbitSweep(SectorAPI sector, long nowMillis, Set<String> sentThisTick) {
        List<StarSystemAPI> systems = sector.getStarSystems();
        if (systems == null || systems.isEmpty()) {
            if (orbitSystemDirectory != null) orbitSystemDirectory.clear();
            return;
        }
        if (orbitSystemDirectory == null) orbitSystemDirectory = new CoopOrbitSystemDirectory(
                coop.seed.CoopWorldIdentityRegistry::locationKey);
        try {
            orbitSystemDirectory.prepare(sector, coop.seed.CoopWorldIdentityRegistry.currentOrNull(sector), systems.size());
        } catch (RuntimeException | LinkageError unavailableMetadata) {
            // Only optional cache metadata is guarded here; the original resolver below still
            // decides whether this current system has a valid address, and may reject it.
            orbitSystemDirectory.clear();
        }
        int index = orbitSweepCursor < 0 || orbitSweepCursor >= systems.size() ? 0 : orbitSweepCursor;
        String systemId = orbitSystemDirectory.keyAt(index, systems.get(index));
        OrbitSweepStep step = nextOrbitSweepSystem(systems.size(), index, systemId, sentThisTick);
        orbitSweepCursor = step.nextCursor();
        if (step.index() >= 0) {
            StarSystemAPI system = systems.get(step.index());
            List<CoopOrbitSync.OrbitEntry> entries = orbitEntries(jumpPointOrbitBodies(system));
            if (!entries.isEmpty()) {
                orbitSweepSystemsSent++;
                orbitSweepJumpPointsSent += entries.size();
                send(CoopMessages.orbitSnapshot(session.sessionId(), service.nextSeq(), nowMillis,
                        step.systemId(), CoopOrbitSync.encode(entries)));
                if (CoopDebug.diagnosticsEnabled()) {
                    CoopLog.info(CoopCampaignReplicator.class, "Coop jump-point orbit sweep sent loc="
                            + system.getId() + " jumpPoints=" + entries.size());
                }
            }
        }
        if (step.cycleCompleted()) {
            // One line per full pass over the sector (~100 s), not one per tick: this is the signal
            // that every jump point in the sector has had its orbit reset at least once.
            CoopLog.info(CoopCampaignReplicator.class, "Coop jump-point orbit sweep completed systems="
                    + orbitSweepSystemsSent + " jumpPoints=" + orbitSweepJumpPointsSent
                    + " scanned=" + systems.size());
            orbitSweepSystemsSent = 0;
            orbitSweepJumpPointsSent = 0;
        }
    }

    private void resetOrbitSweep() {
        orbitSweepCursor = 0;
        orbitSweepSystemsSent = 0;
        orbitSweepJumpPointsSent = 0;
        if (orbitSystemDirectory != null) orbitSystemDirectory.clear();
    }

    /**
     * One step of the orbit sweep's rotating cursor. Pure so the rotation can be pinned without an
     * engine.
     *
     * @param systemIds     the sector's star-system ids, in the engine's order
     * @param cursor        the position to consider this tick (out-of-range restarts at 0, which is
     *                      what a sector whose system list shrank mid-session hands us)
     * @param alreadySent   ids already snapshot this tick as player locations
     * @return the system to send ({@code index == -1} for "nothing this tick"), the cursor for the
     *         next tick, and whether this step closed a full pass over the sector
     */
    static OrbitSweepStep nextOrbitSweepSystem(List<String> systemIds, int cursor, Set<String> alreadySent) {
        if (systemIds == null || systemIds.isEmpty()) {
            return new OrbitSweepStep(-1, null, 0, false);
        }
        int index = cursor < 0 || cursor >= systemIds.size() ? 0 : cursor;
        return nextOrbitSweepSystem(systemIds.size(), index, systemIds.get(index), alreadySent);
    }

    /** Same rotation over a single live directory slot, without building all system IDs. */
    private static OrbitSweepStep nextOrbitSweepSystem(int systemCount, int index, String systemId,
                                                       Set<String> alreadySent) {
        int nextCursor = (index + 1) % systemCount;
        // Advance past a skipped system rather than hunting for the next sendable one: the skip is a
        // system that already got a (larger) snapshot this tick, and one advance per tick is what
        // makes a full pass take exactly N ticks.
        boolean skip = systemId == null || (alreadySent != null && alreadySent.contains(systemId));
        return new OrbitSweepStep(skip ? -1 : index, skip ? null : systemId, nextCursor, nextCursor == 0);
    }

    /** {@link #nextOrbitSweepSystem} result: what to send, where the cursor lands, did a pass close. */
    record OrbitSweepStep(int index, String systemId, int nextCursor, boolean cycleCompleted) {
    }

    /** Captures the current circular orbit of each body, in the order given. */
    private static List<CoopOrbitSync.OrbitEntry> orbitEntries(List<SectorEntityToken> bodies) {
        List<CoopOrbitSync.OrbitEntry> entries = new ArrayList<>(bodies.size());
        for (SectorEntityToken e : bodies) {
            String focusId = e.getOrbitFocus() == null ? null : e.getOrbitFocus().getId();
            entries.add(new CoopOrbitSync.OrbitEntry(e.getId(), focusId,
                    e.getCircularOrbitRadius(), e.getCircularOrbitPeriod(),
                    e.getCircularOrbitAngle()));
        }
        return entries;
    }

    /**
     * The locations one orbit-sync tick snapshots, host's first. Pure so it can be tested without an
     * engine: null (no fleet, no guest mirror) and hyperspace are both "nothing to sync", and the
     * guest's location is added only when it is a genuinely different one — identity first, then id,
     * because the same system can be reached through two references.
     */
    static List<LocationAPI> orbitSyncLocations(LocationAPI hostLocation, LocationAPI guestLocation) {
        List<LocationAPI> out = new ArrayList<>(2);
        if (isOrbitSyncableLocation(hostLocation)) {
            out.add(hostLocation);
        }
        if (isOrbitSyncableLocation(guestLocation) && !isSameLocation(hostLocation, guestLocation)) {
            out.add(guestLocation);
        }
        return out;
    }

    private static boolean isOrbitSyncableLocation(LocationAPI location) {
        return location != null && !location.isHyperspace();
    }

    private static boolean isSameLocation(LocationAPI a, LocationAPI b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        String aId = coop.seed.CoopWorldIdentityRegistry.locationKey(a);
        return aId != null && aId.equals(coop.seed.CoopWorldIdentityRegistry.locationKey(b));
    }

    /** Guest: snap local orbiting bodies to the host's angles (string-id first, then orbit signature). */
    private void applyOrbitSnapshot(CoopMessages.Message message) {
        if (!isGuest()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String locationId = payload.requiredString("locationId");
        List<CoopOrbitSync.OrbitEntry> entries = CoopOrbitSync.decode(
                payload.requiredString("orbits"));
        SectorAPI sector = Global.getSector();
        if (sector == null || entries.isEmpty()) {
            return;
        }
        LocationAPI location = orbitSnapshotLocation(sector, locationId, entries);
        if (location == null) return;
        replayGuard.begin();
        try {
            // Signature index of local syncable bodies, used only as a fallback when an entity id
            // doesn't resolve. (focus|radius|period; consumed entries are removed to break co-orbit
            // ties like the planet 'barad' sharing an orbit with the hex-id nav buoy.)
            Map<String, List<SectorEntityToken>> bySignature = new HashMap<>();
            for (SectorEntityToken e : syncableOrbitBodies(location)) {
                String focusId = e.getOrbitFocus() == null ? null : e.getOrbitFocus().getId();
                bySignature.computeIfAbsent(
                        CoopOrbitSync.signature(focusId, e.getCircularOrbitRadius(), e.getCircularOrbitPeriod()),
                        k -> new ArrayList<>()).add(e);
            }
            // Id index of the target location's entities, built in one pass. The old code called
            // sector.getEntityById() per entry — a sector-wide scan across every location — and at
            // ~70 entries/s that was a measured 67-82 ms frame stall once per second on the guest
            // (2026-08-20 frame-profiler session). Every body in the snapshot lives in one host
            // location, and under the seed-lock fingerprint the guest's same-id bodies live in the
            // same system, so bounding the lookup to the resolved location is also the safer match.
            Map<String, SectorEntityToken> localById = new HashMap<>();
            for (SectorEntityToken e : location.getAllEntities()) {
                if (e != null && e.getId() != null) {
                    localById.putIfAbsent(e.getId(), e);
                }
            }
            int snapped = 0;
            for (CoopOrbitSync.OrbitEntry entry : entries) {
                SectorEntityToken local = resolveLocalBody(entry, localById, bySignature);
                if (local != null) {
                    applyOrbitTo(local, entry, localById, sector);
                    snapped++;
                }
            }
            // 1 Hz, and the concat ran whether or not anything would read it (perf audit #18). It
            // earned its keep in the orbit-desync smoke tests, so it stays — behind the same
            // diagnostics gate as the orbit dump it is read alongside.
            if (CoopDebug.diagnosticsEnabled()) {
                CoopLog.info(CoopCampaignReplicator.class, "Coop ORBIT_SNAPSHOT applied loc=" + locationId
                        + " entries=" + entries.size() + " snapped=" + snapped);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to apply ORBIT_SNAPSHOT", ex);
        } finally {
            replayGuard.end();
        }
    }

    /**
     * The star system with this id, or null. {@code SectorAPI.getStarSystem} matches on <em>name</em>,
     * not id, so the id lookup has to walk the list.
     */
    static LocationAPI orbitSnapshotLocation(SectorAPI sector, String locationId,
                                             List<CoopOrbitSync.OrbitEntry> entries) {
        // A location-keyed authenticated snapshot already names its seed-locked system. Avoid the
        // old sector-wide entity search on every orbit message before using the local entity index.
        if(coop.seed.CoopWorldIdentity.reserved(locationId))
            return coop.seed.CoopWorldIdentityRegistry.resolveLocation(sector,locationId);
        LocationAPI location = starSystemById(sector, locationId);
        if (location != null) return location;
        // Retain legacy/missing-location fallback and hex-id signature matching inside that location.
        for (CoopOrbitSync.OrbitEntry entry : entries) {
            if (CoopOrbitSync.isStableId(entry.entityId())) {
                SectorEntityToken token = sector.getEntityById(entry.entityId());
                if (token != null && token.getContainingLocation() != null)
                    return token.getContainingLocation();
            }
        }
        return null;
    }

    private static LocationAPI starSystemById(SectorAPI sector, String locationId) {
        if (locationId == null || locationId.isEmpty()) {
            return null;
        }
        List<StarSystemAPI> systems = sector.getStarSystems();
        if (systems == null) {
            return null;
        }
        for (StarSystemAPI system : systems) {
            if (system != null && locationId.equals(system.getId())) {
                return system;
            }
        }
        return null;
    }

    /**
     * Resolve the local body for a host orbit entry. ID first: it matches named bodies AND early-gen
     * hex bodies whose ids agree across instances (e.g. the fringe jump-point '1b9'), even when their
     * orbit itself differs — which is exactly why a signature-only match misses it. Falls back to the
     * orbit signature for any body whose id doesn't resolve.
     */
    private SectorEntityToken resolveLocalBody(CoopOrbitSync.OrbitEntry entry,
                                               Map<String, SectorEntityToken> localById,
                                               Map<String, List<SectorEntityToken>> bySignature) {
        SectorEntityToken byId = localById.get(entry.entityId());
        if (byId != null && isSyncableOrbit(byId)) {
            removeFromSignaturePool(bySignature, byId);
            return byId;
        }
        List<SectorEntityToken> candidates = bySignature.get(
                CoopOrbitSync.signature(entry.focusId(), entry.radius(), entry.period()));
        return candidates != null && !candidates.isEmpty() ? candidates.remove(0) : null;
    }

    /**
     * Align a local body to the host entry. If the orbit geometry matches (the common, deterministic
     * case), snap only the angle (preserves any spin / point-down orbit). If radius or period differ
     * — a non-deterministically generated orbit like the fringe jump-point — reset the whole circular
     * orbit so distance and angle both match the host.
     */
    private void applyOrbitTo(SectorEntityToken local, CoopOrbitSync.OrbitEntry entry,
                              Map<String, SectorEntityToken> localById, SectorAPI sector) {
        boolean orbitGeometryDiffers = Math.abs(local.getCircularOrbitRadius() - entry.radius()) > 1f
                || Math.abs(local.getCircularOrbitPeriod() - entry.period()) > 0.5f;
        if (orbitGeometryDiffers) {
            // Rare branch (non-deterministic orbit like the fringe jump-point), so the sector-wide
            // lookup fallback is affordable here; the location map still catches the common case.
            SectorEntityToken focus = localById.get(entry.focusId());
            if (focus == null && entry.focusId() != null) {
                focus = sector.getEntityById(entry.focusId());
            }
            if (focus != null) {
                local.setCircularOrbit(focus, entry.angle(), entry.radius(), entry.period());
                return;
            }
        }
        local.setCircularOrbitAngle(entry.angle());
    }

    /**
     * Only navigationally meaningful orbiting bodies are angle-synced: named string-id entities
     * (planets/moons/stations/relays/gates), jump points, and planets. The asteroid swarm is excluded
     * — its hundreds of near-identical orbits collide on signature and would starve the jump-point
     * match (the symptom: every named body aligned but the fringe jump-point still drifting).
     */
    /**
     * The orbit-sync body set for a location: planets/moons, jump points, and stable-id custom
     * entities (stations, relays, buoys) — the landmarks players navigate by.
     *
     * <p>Enumerated by inclusion from the engine's typed lists, NOT via {@code getAllEntities()}.
     * The all-entities sweep was a measured defect (2026-08-17): with the host's fleet parked in an
     * asteroid belt, the engine's materialized asteroids and ring-band segments passed the old
     * per-entity filter and ballooned the 1 Hz snapshot from 13 entries to 358, none of which the
     * guest could match (per-instance ids, and cosmetic anyway). The typed lists exclude asteroid
     * and ring entities structurally, whatever classes or ids the engine gives them.
     */
    private List<SectorEntityToken> syncableOrbitBodies(LocationAPI location) {
        List<SectorEntityToken> bodies = new ArrayList<>();
        addSyncableOrbitBodies(bodies, location.getPlanets());
        addSyncableOrbitBodies(bodies, location.getJumpPoints());
        addSyncableOrbitBodies(bodies, location.getCustomEntities());
        return bodies;
    }

    private void addSyncableOrbitBodies(List<SectorEntityToken> out,
                                        List<? extends SectorEntityToken> candidates) {
        if (candidates == null) {
            return;
        }
        for (SectorEntityToken e : candidates) {
            if (e != null && isSyncableOrbit(e)) {
                out.add(e);
            }
        }
    }

    private boolean isSyncableOrbit(SectorEntityToken e) {
        return hasCircularOrbit(e)
                && (CoopOrbitSync.isStableId(e.getId()) || e instanceof JumpPointAPI || e instanceof PlanetAPI);
    }

    /** The part of the orbit-sync filter that is about the orbit rather than about the body. */
    private static boolean hasCircularOrbit(SectorEntityToken e) {
        return !(e instanceof CampaignFleetAPI) && e.getOrbit() != null && e.getCircularOrbitRadius() > 0f;
    }

    /**
     * S4-F sweep body set: the orbiting jump points of a system and nothing else.
     *
     * <p>Narrower than {@link #syncableOrbitBodies} on purpose. The sweep visits every system in the
     * sector, so it has to stay a few entries per snapshot; and jump points are the only bodies the
     * sweep needs — planets/moons/stations are generated deterministically and already agree between
     * the engines down to the clock drift the player-location snapshots correct. Both the typed
     * {@code getJumpPoints()} list and the {@code jump_point}-tagged custom entities count, because
     * a modded or scripted jump point may only be the latter.
     */
    private static List<SectorEntityToken> jumpPointOrbitBodies(LocationAPI location) {
        List<SectorEntityToken> bodies = new ArrayList<>();
        addJumpPointOrbitBodies(bodies, location.getJumpPoints());
        addJumpPointOrbitBodies(bodies, location.getCustomEntities());
        return bodies;
    }

    /** Pure half of {@link #jumpPointOrbitBodies}: appends the orbiting jump points, no duplicates. */
    static void addJumpPointOrbitBodies(List<SectorEntityToken> out,
                                        List<? extends SectorEntityToken> candidates) {
        if (candidates == null) {
            return;
        }
        for (SectorEntityToken e : candidates) {
            if (isJumpPointOrbit(e) && !out.contains(e)) {
                out.add(e);
            }
        }
    }

    /** A jump point (typed or tagged) that actually orbits something. */
    static boolean isJumpPointOrbit(SectorEntityToken e) {
        return e != null && hasCircularOrbit(e)
                && (e instanceof JumpPointAPI || e.hasTag(Tags.JUMP_POINT));
    }

    /**
     * Diagnostics only: logs the orbit-sync body count with a per-class breakdown whenever the count
     * changes, so a future stream balloon names its culprit class directly in the log.
     */
    private void maybeDumpOrbitBreakdown(List<SectorEntityToken> bodies) {
        if (!CoopDebug.diagnosticsEnabled() || bodies.size() == lastOrbitBodyCount) {
            return;
        }
        lastOrbitBodyCount = bodies.size();
        Map<String, Integer> byClass = new LinkedHashMap<>();
        for (SectorEntityToken e : bodies) {
            byClass.merge(e.getClass().getSimpleName(), 1, Integer::sum);
        }
        CoopLog.info(CoopCampaignReplicator.class,
                "Coop orbit-sync bodies=" + bodies.size() + " byClass=" + byClass);
    }

    private void removeFromSignaturePool(Map<String, List<SectorEntityToken>> bySignature,
                                         SectorEntityToken e) {
        String focusId = e.getOrbitFocus() == null ? null : e.getOrbitFocus().getId();
        List<SectorEntityToken> list = bySignature.get(
                CoopOrbitSync.signature(focusId, e.getCircularOrbitRadius(), e.getCircularOrbitPeriod()));
        if (list != null) {
            list.remove(e);
        }
    }

    /**
     * The consume watcher's per-entity step: the tracking key for an entity worth watching, or null.
     *
     * <p><b>Which entities are tracked</b> (Phase 12d widening).
     *
     * <p>Was an allowlist of {@code Tags.SALVAGEABLE} only, which silently missed everything nobody
     * had thought to tag: verified in-game on 2026-08-09, {@code nav_buoy_makeshift} is tagged
     * {@code [nav_buoy, neutrino_high, objective, makeshift]} and {@code cargo_pods} is tagged
     * {@code [has_interaction_dialog, neutrino, salvage_music]} — neither carries {@code salvageable},
     * so disassembling a makeshift structure or emptying a pod reported nothing at all.
     *
     * <p>Now: anything salvage-tagged, anything coop-replicated, or any custom entity. Custom
     * entities cover pods and the makeshift structures without naming either. Planets, stars, and
     * jump points are not custom entities and so stay out; fleets are excluded outright because
     * Phase 9 owns them.
     *
     * <p><b>Which key.</b> Coop-replicated entities key on their coop-assigned id because the engine
     * mints its own per client and the two never match; everything else keys on the engine id, which
     * deterministic worldgen makes identical across clients.
     */
    private String consumeKeyIfTracked(SectorEntityToken entity) {
        if (entity == null) {
            return null;
        }
        // The one memory read the whole per-entity pass gets: getMemoryWithoutUpdate() lazily
        // allocates a save-persisted Memory for entities that lack one, so asking twice (once to
        // decide, once to key) doubled that cost across every entity in the location.
        MemoryAPI memory = entity.getMemoryWithoutUpdate();
        boolean coopReplicated = memory != null && memory.contains(CoopWorldEntitySpawn.COOP_ENTITY_TAG);
        if (!shouldTrackForConsume(
                entity instanceof CampaignFleetAPI,
                entity.hasTag(Tags.SALVAGEABLE),
                coopReplicated,
                entity instanceof CustomCampaignEntityAPI)) {
            return null;
        }
        if (coopReplicated) {
            Object coopId = memory.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG);
            if (coopId != null && !String.valueOf(coopId).isBlank()) {
                return String.valueOf(coopId);
            }
        }
        return entity.getId();
    }

    /** Pure decision function (unit-tested) behind {@link #consumeKeyIfTracked}. */
    static boolean shouldTrackForConsume(boolean isFleet, boolean salvageTagged,
                                         boolean coopReplicated, boolean isCustomEntity) {
        if (isFleet) {
            return false; // Phase 9 owns fleet existence
        }
        return salvageTagged || coopReplicated || isCustomEntity;
    }

    /** Finds a replicated entity by coop id, falling back to the engine id for worldgen entities. */
    private SectorEntityToken findEntityForDelta(SectorAPI sector, String entityId) {
        SectorEntityToken byEngineId = coop.seed.CoopWorldIdentityRegistry.resolveEntity(sector,entityId);
        if (byEngineId != null) {
            return byEngineId;
        }
        for (LocationAPI location : sector.getAllLocations()) {
            if (location == null) {
                continue;
            }
            for (SectorEntityToken entity : location.getAllEntities()) {
                MemoryAPI memory = entity == null ? null : entity.getMemoryWithoutUpdate();
                if (memory != null
                        && entityId.equals(String.valueOf(memory.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG)))) {
                    return entity;
                }
            }
        }
        return null;
    }

    /**
     * The local player left cargo pods behind (jettison, or cargo left in stable orbit). Replicate
     * them so the partner can actually pick them up — v1 has no direct trade UI, so pods are the
     * only way the two players can hand each other anything (Phase 12d).
     */
    @Override
    public void onPlayerLeftCargoPods(SectorEntityToken pods) {
        if (!isActive() || pods == null || replayGuard.isReplaying()) {
            return;
        }
        try {
            LocationAPI location = pods.getContainingLocation();
            if (location == null) {
                return;
            }
            String coopEntityId = session.localPlayerId() + ":" + pods.getId();
            pods.getMemoryWithoutUpdate().set(CoopWorldEntitySpawn.COOP_ENTITY_TAG, coopEntityId);

            CoopWorldEntitySpawn spawn = new CoopWorldEntitySpawn(
                    coopEntityId,
                    Entities.CARGO_PODS,
                    coop.seed.CoopWorldIdentityRegistry.locationKey(location),
                    pods.getLocation() == null ? 0f : pods.getLocation().x,
                    pods.getLocation() == null ? 0f : pods.getLocation().y,
                    pods.getVelocity() == null ? 0f : pods.getVelocity().x,
                    pods.getVelocity() == null ? 0f : pods.getVelocity().y,
                    contentsOf(pods));

            CoopWorldDelta delta = new CoopWorldDelta(coopEntityId, CoopWorldDelta.Kind.SPAWN, false,
                    spawn.encode(), session.localPlayerId());
            // Mark locally applied first so the host's echo rebroadcast is a no-op here.
            if (worldLedger.apply(delta)) {
                reportWorldDelta(delta);
                CoopLog.info(CoopCampaignReplicator.class, "Coop reported cargo pod spawn id="
                        + coopEntityId + " stacks=" + spawn.contents().size());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to report cargo pods", ex);
        }
    }

    /**
     * Vanilla's own back-reference from a built objective to the stable location it replaced
     * ({@code Objectives.build} sets it to the removed entity, api_src
     * {@code rulecmd/salvage/Objectives.java:387}). There is no {@code MemFlags} constant for it.
     */
    private static final String ORIGINAL_STABLE_LOCATION = "$originalStableLocation";

    /**
     * Whether a newly-appeared entity is a player construction the peer needs materialized.
     *
     * <p>Two shapes, both of them halves of the same vanilla round trip. Building runs
     * {@code Objectives.build}: {@code addCustomEntity(null, null, comm_relay_makeshift|
     * nav_buoy_makeshift|sensor_array_makeshift, player)}, copy the stable location's orbit, remove
     * the stable location. Disassembling runs {@code Objectives.salvage}, which does the reverse and
     * puts a fresh {@code stable_location} back. Both create the entity with a null id, so the engine
     * mints one per client and the peer could never resolve it — hence a coop id and a SPAWN, exactly
     * as for cargo pods.
     *
     * <p>Already-coop-tagged entities are excluded, which is what stops the peer's applied copy from
     * being re-reported straight back at the originator.
     */
    private static boolean isReplicableConstruction(SectorEntityToken entity) {
        MemoryAPI memory = entity.getMemoryWithoutUpdate();
        if (memory != null && memory.contains(CoopWorldEntitySpawn.COOP_ENTITY_TAG)) {
            return false;
        }
        return isConstructionShape(entity.hasTag(Tags.OBJECTIVE), entity.hasTag(Tags.MAKESHIFT),
                entity.hasTag(Tags.STABLE_LOCATION));
    }

    /**
     * Pure decision function (unit-tested) behind {@link #isReplicableConstruction}.
     *
     * <p>{@code objective && makeshift} rather than {@code objective} alone: gen-time comm relays and
     * nav buoys carry {@code objective} too, and they exist identically on both clients already —
     * only the makeshift variants are player-built ({@code custom_entities.json} tags them
     * {@code [..., "objective", "makeshift"]}).
     */
    static boolean isConstructionShape(boolean objective, boolean makeshift, boolean stableLocation) {
        return (objective && makeshift) || stableLocation;
    }

    /**
     * Tag a local construction with a coop id and report it as a {@code SPAWN}.
     *
     * @return the assigned coop id, or {@code null} when nothing was reported.
     */
    private String reportLocalConstruction(SectorEntityToken built, LocationAPI location) {
        try {
            String coopEntityId = session.localPlayerId() + ":" + built.getId();
            MemoryAPI memory = built.getMemoryWithoutUpdate();
            if (memory == null) {
                return null;
            }
            memory.set(CoopWorldEntitySpawn.COOP_ENTITY_TAG, coopEntityId);

            SectorEntityToken focus = built.getOrbitFocus();
            CoopWorldEntitySpawn.Orbit orbit = focus == null || focus.getId() == null
                    ? CoopWorldEntitySpawn.Orbit.NONE
                    : new CoopWorldEntitySpawn.Orbit(focus.getId(), built.getCircularOrbitAngle(),
                            built.getCircularOrbitRadius(), built.getCircularOrbitPeriod());
            FactionAPI faction = built.getFaction();
            CoopWorldEntitySpawn spawn = new CoopWorldEntitySpawn(
                    coopEntityId,
                    built.getCustomEntityType(),
                    coop.seed.CoopWorldIdentityRegistry.locationKey(location),
                    built.getLocation() == null ? 0f : built.getLocation().x,
                    built.getLocation() == null ? 0f : built.getLocation().y,
                    0f, 0f,
                    Map.of(),
                    faction == null || faction.getId() == null ? "" : faction.getId(),
                    consumedStableLocationId(memory),
                    orbit);

            CoopWorldDelta delta = new CoopWorldDelta(coopEntityId, CoopWorldDelta.Kind.SPAWN, false,
                    spawn.encode(), session.localPlayerId());
            // Ledger first, so the host's echo rebroadcast is a no-op here (same as the pod path).
            if (worldLedger.apply(delta)) {
                reportWorldDelta(delta);
                CoopLog.info(CoopCampaignReplicator.class, "Coop reported construction id="
                        + coopEntityId + " type=" + spawn.entityType() + " faction="
                        + spawn.factionId() + " consumed=" + spawn.consumedEntityId());
            }
            return coopEntityId;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Failed to report a local construction", ex);
            return null;
        }
    }

    /** The stable location vanilla removed to make room for this objective, keyed as a CONSUME would. */
    private String consumedStableLocationId(MemoryAPI memory) {
        Object original = memory.get(ORIGINAL_STABLE_LOCATION);
        if (original instanceof SectorEntityToken token) {
            String key = consumeKeyIfTracked(token);
            return key == null ? "" : key;
        }
        return "";
    }

    /**
     * Everything a pod holds, keyed {@code KIND:id}. Commodities alone would silently drop the
     * weapons, fighters, and ships players most want to hand each other — and a vanishing ship is a
     * far worse failure than a missing crate of supplies.
     */
    private Map<String, Integer> contentsOf(SectorEntityToken pods) {
        Map<String, Integer> out = new LinkedHashMap<>();
        CargoAPI cargo = pods instanceof CustomCampaignEntityAPI custom ? custom.getCargo() : null;
        if (cargo == null) {
            return out;
        }
        for (CargoStackAPI stack : cargo.getStacksCopy()) {
            CoopMarketInventory.StackRef ref = marketRuntime.inventory().classify(stack);
            if (ref == null) {
                continue;
            }
            CoopWorldEntitySpawn.ItemKind kind = spawnKindOf(ref.kind());
            if (kind == null) {
                continue;
            }
            int size = Math.round(stack.getSize());
            if (size > 0) {
                out.merge(CoopWorldEntitySpawn.key(kind, ref.id()), size, Integer::sum);
            }
        }
        FleetDataAPI ships = cargo.getMothballedShips();
        if (ships != null) {
            for (FleetMemberAPI member : ships.getMembersListCopy()) {
                String variantId = marketRuntime.inventory().shipVariantId(member);
                if (variantId != null) {
                    out.merge(CoopWorldEntitySpawn.key(
                            CoopWorldEntitySpawn.ItemKind.SHIP, variantId), 1, Integer::sum);
                }
            }
        }
        return out;
    }

    /**
     * The pod-content kind a cargo-stack kind maps to, or null when the stack cannot be pod content.
     *
     * <p>Deliberately no {@code default -> COMMODITY}. That default is what mangled a jettisoned AI
     * core: a SPECIAL stack fell through it and was re-materialized on the partner's client as a
     * commodity of the same id, i.e. as nothing at all. Unmapped kinds are now skipped, loudly-shaped
     * (an exhaustive switch, so a new ItemKind is a compile error here rather than a silent
     * mis-materialization).
     */
    private static CoopWorldEntitySpawn.ItemKind spawnKindOf(CoopMarketSync.ItemKind kind) {
        return switch (kind) {
            case COMMODITY -> CoopWorldEntitySpawn.ItemKind.COMMODITY;
            case WEAPON -> CoopWorldEntitySpawn.ItemKind.WEAPON;
            case FIGHTER -> CoopWorldEntitySpawn.ItemKind.FIGHTER;
            case SHIP -> CoopWorldEntitySpawn.ItemKind.SHIP;
            case SPECIAL -> CoopWorldEntitySpawn.ItemKind.SPECIAL;
            // People are not cargo and can never be in a pod.
            case OFFICER, MERC, ADMIN -> null;
        };
    }

    /** Materializes a replicated world entity on this client. */
    private void applySpawnToEngine(CoopWorldDelta delta) {
        SectorAPI sector = Global.getSector();
        if (sector == null) {
            return;
        }
        CoopWorldEntitySpawn spawn = CoopWorldEntitySpawn.decode(delta.newStateJson());
        if (findEntityForDelta(sector, spawn.coopEntityId()) != null) {
            return; // already materialized (duplicate packet, or our own echo)
        }
        LocationAPI location = locationById(sector, spawn.locationId());
        if (location == null) {
            CoopLog.warn(CoopCampaignReplicator.class, "Cannot spawn coop entity "
                    + spawn.coopEntityId() + ": unknown location " + spawn.locationId());
            return;
        }
        SectorEntityToken entity = location.addCustomEntity(null, null, spawn.entityType(),
                spawn.factionId().isBlank() ? Factions.NEUTRAL : spawn.factionId());
        entity.getLocation().set(spawn.x(), spawn.y());
        // Velocity rides the wire because Misc.addCargoPods draws it from Math.random().
        entity.getVelocity().set(spawn.velocityX(), spawn.velocityY());
        if (Entities.CARGO_PODS.equals(spawn.entityType())) {
            // Misc.addCargoPods' own post-creation tweaks. Deliberately not applied to a built
            // objective: a comm relay's sensor profile and discoverability come from its spec, and
            // pinning them to the pod values would make the peer's copy read wrong on the map.
            entity.setSensorProfile(1f);
            entity.setDiscoverable(null);
            entity.setDiscoveryXP(null);
        }
        applySpawnOrbit(sector, entity, spawn);
        entity.getMemoryWithoutUpdate().set(CoopWorldEntitySpawn.COOP_ENTITY_TAG, spawn.coopEntityId());
        removeConsumedStableLocation(sector, spawn);
        if (entity instanceof CustomCampaignEntityAPI custom && custom.getCargo() != null) {
            for (Map.Entry<String, Integer> entry : spawn.contents().entrySet()) {
                addSpawnContent(custom.getCargo(), entry.getKey(), entry.getValue());
            }
        }
        pinMirrorExpiry(entity);
        CoopLog.info(CoopCampaignReplicator.class, "Coop materialized entity " + spawn.coopEntityId()
                + " type=" + spawn.entityType() + " faction=" + spawn.factionId()
                + " in " + spawn.locationId());
    }

    /**
     * Put a replicated construction in the same orbit the originator's copy holds.
     *
     * <p>Vanilla copies the orbit object straight off the entity it replaces
     * ({@code built.setOrbit(entity.getOrbit().makeCopy())}); here the four circular-orbit numbers
     * ride the wire instead, so the apply does not depend on the replaced stable location still being
     * present. Its {@code CONSUME} is emitted by the same watcher pass and may land first.
     *
     * <p>The focus is a gen-time body (a planet or a star), so its engine id resolves on both
     * clients. If it does not, the entity keeps the fixed position that already rode along — wrong as
     * it drifts, but present and interactable, which is the better failure.
     */
    private void applySpawnOrbit(SectorAPI sector, SectorEntityToken entity,
                                 CoopWorldEntitySpawn spawn) {
        CoopWorldEntitySpawn.Orbit orbit = spawn.orbit();
        if (!orbit.isPresent()) {
            return;
        }
        SectorEntityToken focus = findEntityForDelta(sector, orbit.focusId());
        if (focus == null) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop spawn " + spawn.coopEntityId()
                    + " keeps its fixed position: unknown orbit focus " + orbit.focusId());
            return;
        }
        entity.setCircularOrbit(focus, orbit.angle(), orbit.radius(), orbit.period());
    }

    /**
     * Remove the stable location a construction consumed, if this client still has it.
     *
     * <p>Redundant with the {@code CONSUME} the originator's watcher emits for the same entity, and
     * that redundancy is the point: whichever of the two lands first does the removal and the other
     * finds nothing to do. The tag check keeps a stale or malformed id from deleting something else.
     */
    private void removeConsumedStableLocation(SectorAPI sector, CoopWorldEntitySpawn spawn) {
        if (spawn.consumedEntityId().isBlank()) {
            return;
        }
        SectorEntityToken consumed = findEntityForDelta(sector, spawn.consumedEntityId());
        if (consumed == null || consumed.getContainingLocation() == null) {
            return;
        }
        if (!consumed.hasTag(Tags.STABLE_LOCATION)) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop spawn " + spawn.coopEntityId()
                    + " names " + spawn.consumedEntityId() + " as its consumed stable location, but"
                    + " that entity is not one; leaving it alone");
            return;
        }
        consumed.getContainingLocation().removeEntity(consumed);
        CoopLog.info(CoopCampaignReplicator.class, "Coop removed stable location "
                + spawn.consumedEntityId() + " consumed by construction " + spawn.coopEntityId());
    }

    /**
     * Stop a mirrored copy from expiring on a timer of its own.
     *
     * <p>Decay is not a script the creator attaches and we can decline to copy: {@code cargo_pods}
     * declares {@code CargoPodsEntityPlugin} as its {@code pluginClass} in
     * {@code data/config/custom_entities.json}, so every {@code addCustomEntity(Entities.CARGO_PODS,
     * ...)} — including the one above — gets the decay plugin whether we want it or not, running its
     * own {@code elapsed} from zero. Worse, the plugin's {@code maxDays} only grows past its 1-day
     * default inside {@code updateBaseMaxDays()}, which it calls only while the entity is in the
     * <em>local</em> player's current location: the mirror of a pod dropped in a system the receiving
     * player is nowhere near therefore expires after a single day. Whichever copy expires first while
     * its own player is in that location is reported as a {@code CONSUME}, which then takes the
     * still-live original out from under the player who created it.
     *
     * <p>So the mirror never expires; decay stays owned by the creating client, which reports the
     * removal as a {@code CONSUME} and takes the pod out on both sides — which is what the old
     * comment here claimed was already happening.
     */
    void pinMirrorExpiry(SectorEntityToken entity) {
        try {
            if (entity != null && entity.getCustomPlugin() instanceof CargoPodsEntityPlugin pods) {
                pods.setNeverExpire(true);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class,
                    "Failed to pin the mirrored entity's expiry; it may decay on its own", ex);
        }
    }

    /** Adds one {@code KIND:id} content entry back into a materialized pod's cargo. */
    private void addSpawnContent(CargoAPI cargo, String key, int quantity) {
        int split = key.indexOf(':');
        if (split <= 0 || split == key.length() - 1) {
            CoopLog.warn(CoopCampaignReplicator.class, "Malformed spawn content key: " + key);
            return;
        }
        String id = key.substring(split + 1);
        CoopWorldEntitySpawn.ItemKind kind;
        try {
            kind = CoopWorldEntitySpawn.ItemKind.valueOf(key.substring(0, split));
        } catch (IllegalArgumentException ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Unknown spawn content kind in key: " + key);
            return;
        }
        try {
            switch (kind) {
                case COMMODITY -> cargo.addCommodity(id, quantity);
                case WEAPON -> cargo.addWeapons(id, quantity);
                case FIGHTER -> cargo.addFighters(id, quantity);
                case SPECIAL -> marketRuntime.inventory().addSpecial(cargo, id, quantity);
                // Pod ships still key by variant id, so they still arrive pristine (see
                // CoopWorldEntitySpawn.ItemKind.SHIP).
                case SHIP -> marketRuntime.inventory().addMothballedShipsByVariant(cargo, id, quantity);
            }
        } catch (RuntimeException | LinkageError ex) {
            // A variant or spec this client cannot resolve: skip that stack rather than lose the pod.
            CoopLog.warn(CoopCampaignReplicator.class, "Could not restore pod content " + key, ex);
        }
    }

    private LocationAPI locationById(SectorAPI sector, String locationId) {
        if (locationId == null || locationId.isBlank()) {
            return null;
        }
        if(coop.seed.CoopWorldIdentity.reserved(locationId))
            return coop.seed.CoopWorldIdentityRegistry.resolveLocation(sector,locationId);
        for (LocationAPI location : sector.getAllLocations()) {
            if (location != null && locationId.equals(location.getId())) {
                return location;
            }
        }
        LocationAPI hyperspace = sector.getHyperspace();
        return hyperspace != null && locationId.equals(hyperspace.getId()) ? hyperspace : null;
    }

    /** Test seam: replaces the {@code COLONY_MGMT} engine write, so a test can make it fail. */
    void setColonyMgmtApplyForTest(Predicate<CoopColonyManagement.State> apply) {
        colonySession.managementApply(apply);
    }

    /** Test seam: the guest hire baseline a snapshot would have installed. */
    void setHireBaselineForTest(String marketId, Map<String, CoopMarketSync.ItemKind> baseline) {
        marketRuntime.putHireBaseline(marketId, new LinkedHashMap<>(baseline));
    }

    /** Test seam: the current guest hire baseline for a market, or null. */
    Map<String, CoopMarketSync.ItemKind> hireBaselineForTest(String marketId) {
        return marketRuntime.hireBaseline(marketId);
    }

    /** Test seam: in play this is reached from the salvage watcher's per-frame removal diff. */
    void reportLocalSalvageConsumeForTest(String entityId) {
        reportLocalSalvageConsume(entityId);
    }

    private void reportLocalSalvageConsume(String entityId) {
        CoopWorldDelta delta = new CoopWorldDelta(entityId, CoopWorldDelta.Kind.CONSUME, true, "",
                session.localPlayerId());
        // Mark applied locally so we never re-report it and the host's rebroadcast echo is a no-op.
        if (worldLedger.apply(delta)) {
            reportWorldDelta(delta);
            // Phase 21 red-team item 11. handleWorldDelta tallies the salvage that arrives over the
            // wire, which is the *other* client's. This is the local one, and behind the same ledger:
            // apply() returns true once per entity, so the echo that comes back cannot double-count.
            tally(StatsSink::onSalvageConsumed);
            CoopLog.info(CoopCampaignReplicator.class, "Coop salvage CONSUME reported entity=" + entityId);
        }
    }

    // ---- World-affecting abilities ------------------------------------------------------------

    @Override
    public void onPlayerActivatedAbility(AbilityPlugin ability, Object param) {
        if (!isActive() || ability == null) {
            return;
        }
        // Entry guard, matching every other capture path: never re-capture while applying a host
        // packet. Latent today (no replay path fires abilities) but the odd one out without it.
        if (replayGuard.isReplaying()) {
            return;
        }
        String abilityId = ability.getId();
        if (!CoopAbilityArbiter.isWorldAffecting(abilityId)) {
            return; // purely-local ability; not arbitrated
        }
        // Guest reports its world-affecting ability up to the host; the host applies/broadcasts.
        if (isGuest() && !replayGuard.isReplaying()) {
            send(CoopMessages.abilityActivate(session.sessionId(), service.nextSeq(), now(),
                    abilityId, session.localPlayerId(), ""));
            CoopLog.info(CoopCampaignReplicator.class, "Coop ABILITY_ACTIVATE (world) abilityId=" + abilityId);
        }
    }

    private void hostHandleAbilityActivate(CoopMessages.Message message) {
        if (!isHost() || !isActive()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String abilityId = payload.requiredString("abilityId");
        String playerId = payload.requiredString("playerId");
        // The host applies the world-affecting effect against its authoritative NPC fleets/world by
        // running the vanilla ability plugin on the guest's mirror fleet (Phase 12c A1). NPC fleet
        // state changes propagate back to the guest via the Phase 9 NPC_FLEET_SET rebroadcast, and
        // the interdiction standing hit rides the existing REP_DELTA capture.
        CoopAbilityEffectApplier.Decision decision = CoopAbilityEffectApplier.apply(abilityId, playerId);
        CoopLog.info(CoopCampaignReplicator.class, "Coop applied ABILITY_ACTIVATE abilityId=" + abilityId
                + " playerId=" + playerId + " decision=" + decision);
    }

    // ---- Engine helpers (defensive) -----------------------------------------------------------

    // Captures one submarket's stock as the Trade (or Storage) screen shows it: commodities,
    // weapons, fighters and specials (cargo stacks) plus ships (one listing per mothballed hull,
    // carrying its full CoopShipDetail). The hireable officer/merc/admin pool lives on the market
    // rather than in a submarket, so captureHireablePool rides the open-market snapshot only.
    // Which submarkets may be named here is submarketCargo's allowlist.


    static CoopShipDetail captureShipDetail(FleetMemberAPI member) { return SHIP_DETAILS.captureShipDetail(member); }


    // ---- Hireable officers / mercenaries / administrators (Phase 12c gap 2d) --------------------
    //
    // CoopMarketPeople shares the host's native recruitment pool and confirms guest hires against
    // their local roster when the market closes.


    /** The campaign clock's timestamp, or 0 when there is no readable clock. Total. */
    private long campaignTimestamp() {
        try {
            SectorAPI sector = Global.getSector();
            CampaignClockAPI clock = sector == null ? null : sector.getClock();
            return clock == null ? 0L : clock.getTimestamp();
        } catch (RuntimeException | LinkageError ex) {
            return 0L;
        }
    }


    private float playerRelationshipTo(String factionId) {
        FactionAPI player = playerFaction();
        return player == null ? CoopRepDelta.BASELINE : player.getRelationship(factionId);
    }

    private static float clampRelationship(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }

    private FactionAPI playerFaction() {
        SectorAPI sector = Global.getSector();
        return sector == null ? null : sector.getPlayerFaction();
    }

    private long lastDeferredPersonRepMillis;
    private int personRepBroadcastCursor;
    @SuppressWarnings("unchecked") private Map<String,Float> savedPersonReputation(){
        var sector=Global.getSector();if(sector==null||sector.getPersistentData()==null)return new LinkedHashMap<>();
        return (Map<String,Float>)sector.getPersistentData().computeIfAbsent("coop.sharedPersonReputation.v1",k->new LinkedHashMap<String,Float>());
    }
    private void rememberPersonReputation(String id,float value){
        var saved=savedPersonReputation();if(saved.containsKey(id)||saved.size()<2048)saved.put(id,value);
    }
    /** A generated giver may not exist on another machine yet. Preserve the canonical relation,
     * then apply it when the native person becomes available; never create a second giver/task. */
    private void tickDeferredPersonReputation(){
        if(!isActive()||replayGuard.isReplaying())return;
        long current=now();if(lastDeferredPersonRepMillis!=0&&current-lastDeferredPersonRepMillis<30000)return;
        lastDeferredPersonRepMillis=current;
        var saved=savedPersonReputation();replayGuard.begin();
        try{for(var row:saved.entrySet()){
            var person=findPerson(row.getKey());
            if (person == null || person.getRelToPlayer() == null) continue;
            var relationship = person.getRelToPlayer();
            float projected = isGuest() ? CoopPersonalReputation.project(Global.getSector(), session.localPlayerId(),
                    CoopRepDelta.TargetType.PERSON, row.getKey(), row.getValue(), relationship.getRel()) : row.getValue();
            relationship.setRel(projected);
        }}finally{replayGuard.end();}
        // Bounded repair for missed updates/reconnects, using the existing absolute REP_DELTA.
        if(isHost()&&!saved.isEmpty()){
            var entries=new ArrayList<>(saved.entrySet());int count=Math.min(32,entries.size());
            for(int i=0;i<count;i++){var row=entries.get(Math.floorMod(personRepBroadcastCursor++,entries.size()));send(CoopMessages.repDelta(session.sessionId(),service.nextSeq(),current,CoopRepDelta.TargetType.PERSON.name(),row.getKey(),0,row.getValue()));}
        }
    }
    private PersonAPI findPerson(String personId) {
        SectorAPI sector = Global.getSector();
        if (sector == null) {
            return null;
        }
        var person=sector.getImportantPeople()==null?null:sector.getImportantPeople().getPerson(personId);if(person!=null)return person;
        if(sector.getIntelManager()!=null)for(Object entry:sector.getIntelManager().getIntel()){
            if(entry instanceof com.fs.starfarer.api.impl.campaign.missions.hub.HubMission mission){var giver=mission.getPerson();if(giver!=null&&personId.equals(giver.getId()))return giver;}
        }
        return null;
    }

    private void send(CoopMessages.Message message) {
        service.send(message);
    }

    /**
     * Phase 20.5 unicast: an answer that is only meaningful to the peer that asked. A null or unknown
     * id falls back to a broadcast inside the transport, which is what every pre-lobby and
     * host-originated case wants.
     */
    private void sendTo(String senderId, CoopMessages.Message message) {
        service.sendTo(senderId, message);
    }

    private long now() {
        return clock.getAsLong();
    }

    private boolean isHost() {
        return service.role() == CoopConnectionRole.HOST;
    }

    private boolean isGuest() {
        return service.role() == CoopConnectionRole.GUEST;
    }

    private boolean isActive() {
        return session.handshakeValidated() && session.seedLong() != null && session.sessionId() != null;
    }

    // ---- Accessors (wiring + tests) -----------------------------------------------------------

    public ReplayGuard replayGuard() {
        return replayGuard;
    }

    public float repRelationship(CoopRepDelta.TargetType type, String targetId) {
        return CoopRepDelta.relationship(repTable, type, targetId);
    }

    public CoopFactionRelations factionRelations() {
        return factionRelations;
    }

    public CoopMissionBoardSync missionBoard() {
        return barSession.board();
    }

    public CoopMarketSync marketSync() {
        return marketRuntime.sync();
    }

    public CoopWorldDelta.Ledger worldLedger() {
        return worldLedger;
    }

    public CoopRaidOutcomeSync.Ledger raidLedger() {
        return raidLedger;
    }

    public CoopColonySync.Ledger colonyLedger() {
        return colonySession.lifecycleLedger();
    }

    public CoopColonyManagement.Ledger colonyMgmtLedger() {
        return colonySession.managementLedger();
    }

    public CoopColonyManagement.Diff colonyMgmtDiff() {
        return colonySession.managementDiff();
    }

    public CoopColonyManagement.Poll colonyMgmtPoll() {
        return colonySession.managementPoll();
    }

    /** Test/diagnostic seam: month-end banners not yet posted to the campaign UI. */
    public int pendingIncomeBannerCount() {
        return colonySession.pendingIncomeBannerCount();
    }

    /** Test/diagnostic seam: the last warning set the guest was told to reconcile against. */
    public List<CoopExpeditionWarning> desiredExpeditionWarnings() {
        return colonySession.warnings();
    }

    public CoopSkeletonMutationWatcher skeletonWatcher() {
        return skeletonWatcher;
    }

    // ---- Phase 30 agent-bridge facades (dev tooling) -------------------------------------------
    //
    // The dormant agent bridge (coop.debug.CoopAgentBridge, -Dcoop.debug.bridge=<port>) is the
    // *second* caller of the capture and apply routines below. They stay private because the
    // replication path is their only production caller; these narrow public wrappers exist so the
    // bridge does not grow a parallel set of state readers that could drift from the wire's.
    // Nothing in the replication path calls them.

    public List<CoopMarketSync.StockItem> captureMarketStockForBridge(MarketAPI market, String specId,
                                                                     boolean stockFirst) { return marketRuntime.captureMarketStockForBridge(market,specId,stockFirst); }

    public boolean submarketStockedForBridge(MarketAPI market, String specId) { return marketRuntime.submarketStockedForBridge(market,specId); }

    /** Bridge-only: second caller of {@link #collectSurveyState}. */
    public void collectSurveyStateForBridge(LocationAPI location, Map<String, String> surveyOut,
                                            Map<String, String> ruinsOut) {
        if (location == null) {
            return;
        }
        collectSurveyState(location, surveyOut, ruinsOut);
    }

    /**
     * Bridge-only: second caller of {@link #applySurveyLevelToEngine}, so the {@code surveyset} verb
     * writes through the same max-wins/{@code setFullySurveyed} path a replicated SURVEY delta does.
     */
    public void applySurveyLevelForBridge(String planetId, String surveyLevelName) {
        skeletonWrites.apply(new CoopWorldDelta(planetId, CoopWorldDelta.Kind.SURVEY, false,
                surveyLevelName, session.localPlayerId()));
    }

    /**
     * Bridge-only: second caller of {@link CoopSkeletonNativeWrites}, so the
     * {@code objective} verb flips ownership through the same engine writes the dialog's capture
     * ends up producing (faction set + {@code OBJECTIVE_NON_FUNCTIONAL} cleared).
     */
    public void applyObjectiveOwnershipForBridge(String entityId, String factionId) {
        skeletonWrites.apply(new CoopWorldDelta(entityId,
                CoopWorldDelta.Kind.OBJECTIVE_OWNERSHIP, false, factionId, session.localPlayerId()));
    }

    // ---- Phase 32 addition B: credit transfer ----------------------------------------------------

    /**
     * The credit transfer this replicator owns, installed as the static handle the options page
     * reads. Constructed here rather than in the pump because this is the class that already has
     * the session, the sequence counter and the send seam it needs, and because the inbound half is
     * an ordinary case on {@link #handle}.
     */
    private CoopCreditTransfer creditTransfer = CoopCreditTransfer.live(new GrantLink());
    private java.util.List<CoopMessages.LobbyPlayer> creditRoster=java.util.List.of();
    public void updateCreditRoster(java.util.List<CoopMessages.LobbyPlayer> rows){creditRoster=java.util.List.copyOf(rows);}
    private java.util.List<CoopDirectedCreditTransfer.Recipient> creditPlayers(){
        var players=new java.util.LinkedHashMap<String,CoopDirectedCreditTransfer.Recipient>();
        players.put(session.localPlayerId(),new CoopDirectedCreditTransfer.Recipient(session.localPlayerId(),session.localName()));
        for(var p:session.peerRegistry().snapshot())if(p.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED&&p.handshakeValidated()&&p.seedLocked())
            players.put(p.playerId(),new CoopDirectedCreditTransfer.Recipient(p.playerId(),p.name()));
        if(isGuest())for(var p:creditRoster)if(p.reconnectingMillis()<0&&p.reason().isBlank()
                &&coop.session.CoopJoinPhase.parse(p.phase(),coop.session.CoopJoinPhase.LINK_ESTABLISHED).atLeast(coop.session.CoopJoinPhase.SNAPSHOT_APPLIED))
            players.put(p.playerId(),new CoopDirectedCreditTransfer.Recipient(p.playerId(),p.name()));
        return java.util.List.copyOf(players.values());
    }
    private void configureDirectedCredits(){
        creditTransfer.enableDirected(new CoopDirectedCreditTransfer.Context(){
            public String localId(){return session.localPlayerId();}
            public String hostId(){return isHost()?session.localPlayerId():session.remotePlayerId();}
            public boolean host(){return isHost();}
            public boolean active(){return isActive()&&service.isConnected();}
            public java.util.List<CoopDirectedCreditTransfer.Recipient> players(){return creditPlayers();}
            public boolean online(String id){
                if(id==null||creditPlayers().stream().noneMatch(p->p.playerId().equals(id)))return false;
                if(id.equals(session.localPlayerId()))return true;
                return isHost()?service.isPeerConnected(id):service.isConnected();
            }
            public String mintId(){return new GrantLink().mintLedgerId()+"-"+java.util.UUID.randomUUID();}
            public long now(){return CoopCampaignReplicator.this.now();}
            public boolean send(String recipient,CoopDirectedCreditTransfer.Envelope envelope){
                return service.sendToPeerIfConnected(recipient,CoopDirectedCreditTransfer.message(session.sessionId(),service.nextSeq(),now(),envelope));
            }
        });
    }

    {
        // Field initializer, not the constructor: there are two constructors and only one of them
        // does any work, and installing from a field block cannot be forgotten by a third.
        CoopCreditTransfer.install(creditTransfer);
    }

    /** The wire half of {@link CoopCreditTransfer}, bound to this replicator's session and service. */
    private final class GrantLink implements CoopCreditTransfer.Link {

        @Override
        public boolean canSend() {
            return isActive() && service.isConnected()
                    && service.role() != coop.net.CoopConnectionRole.NONE;
        }

        @Override
        public String mintLedgerId() {
            // Session id, player id and the transport's own monotonic sequence: unique without a
            // UUID, and readable in a log line next to the seq of the message carrying it.
            //
            // The session id is not decoration (credit red-team P1-3). nextSeq lives on
            // CoopNetService, and loading a save builds a fresh one, so the counter restarts at 1 on
            // the supported rejoin path - while the peer's applied-ledger survives the whole
            // reconnect grace. Without the session prefix a grant from the rejoined session could
            // reuse an id the peer had already paid, and the peer would log "already applied" and
            // credit nothing while the sender showed a "Sent" line.
            return session.sessionId() + "-" + session.localPlayerId() + "-" + service.nextSeq();
        }

        @Override
        public void sendGrant(String ledgerId, int amount, String reason) {
            send(CoopMessages.creditsGrant(session.sessionId(), service.nextSeq(), now(),
                    ledgerId, amount, reason));
        }
    }

    /** The sender-side transfer, for the options page's Send button and for tests. */
    public CoopCreditTransfer creditTransfer() {
        return creditTransfer;
    }

    /**
     * Test seam: swaps the live wallet and feed for a fake while keeping this replicator's real
     * {@link GrantLink}, so a test exercises the actual session id, sequence and ledger-id minting
     * rather than a stand-in for them. Never called from production code.
     */
    CoopCreditTransfer replaceCreditTransferEngineForTest(CoopCreditTransfer.Engine engine) {
        creditTransfer = new CoopCreditTransfer(engine, new GrantLink());
        configureDirectedCredits();
        CoopCreditTransfer.install(creditTransfer);
        return creditTransfer;
    }

    /**
     * Inbound {@code CREDITS_GRANT}: credit the local player once per ledger id. Both roles receive;
     * this is the one message on the wire that moves money and it moves it in either direction.
     *
     * <p>A malformed grant is logged and dropped rather than guessed at — see
     * {@link CoopMessages#parseCreditsGrant}.
     */
    private void handleCreditsGrant(CoopMessages.Message message) {
        try {
            if(CoopDirectedCreditTransfer.directed(message)){
                if(!java.util.Objects.equals(session.sessionId(),message.sessionId())||message.senderId()==null)return;
                creditTransfer.directed().handle(message.senderId(),CoopDirectedCreditTransfer.Envelope.parse(message.payloadJson()));return;
            }
            CoopMessages.CreditsGrant grant = CoopMessages.parseCreditsGrant(message);
            creditTransfer.receive(grant.ledgerId(), grant.amount(), grant.reason());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCampaignReplicator.class, "Coop could not apply a CREDITS_GRANT", ex);
        }
    }
    // Keep new anonymous adapters after original members to retain their existing JVM class names.
    private coop.colony.CoopColonyRecovery colonyRecovery(){
        if(colonySession.recovery()==null)colonySession.recovery(new coop.colony.CoopColonyRecovery(service,session,clock,new coop.colony.CoopColonyRecovery.World(){
            private Object priorSector,priorData;private String campaign="",seed="",fingerprint="",key="";
            public Object scope(){return Global.getSector();}
            public Map<String,Object> persistentData(){var s=Global.getSector();return s==null?null:s.getPersistentData();}
            public String identity(){
                var s=Global.getSector();if(s==null)return "";
                var pd=s.getPersistentData();String c=coop.seed.CoopSeedSync.currentCampaignId();
                String actual=s.getSeedString(),expected=session.seedString(),fp=session.sectorFingerprint();
                if(c==null||c.isBlank()||actual==null||!Objects.equals(actual,expected)||fp==null||fp.isBlank())return "";
                // Compare cheap, already accepted primitive identities. No per-frame planet/hash scan.
                if(priorSector!=s||priorData!=pd||!campaign.equals(c)||!seed.equals(actual)||!fingerprint.equals(fp)){
                    priorSector=s;priorData=pd;campaign=c;seed=actual;fingerprint=fp;key=c+"\n"+actual+"\n"+fp;
                }
                return key;
            }
            private MarketAPI market(String planet,String market){
                var s=Global.getSector();if(s==null||planet==null||planet.isBlank()||market==null||market.isBlank())return null;
                var entity=s.getEntityById(planet);if(!(entity instanceof PlanetAPI p)||p.isStar())return null;
                var found=p.getMarket(); // Native getter converts a condition market to regular API form.
                return found!=null&&market.equals(found.getId())&&found.getPrimaryEntity()!=null
                        &&planet.equals(found.getPrimaryEntity().getId())?found:null;
            }
            public coop.colony.CoopColonyRecovery.Target inspect(String planet,String market){
                var m=market(planet,market);if(m==null)return coop.colony.CoopColonyRecovery.Target.MISSING;
                if(m.isPlanetConditionMarketOnly()&&!m.isPlayerOwned()&&!m.isInEconomy())return coop.colony.CoopColonyRecovery.Target.VACANT;
                if(!m.isPlanetConditionMarketOnly()&&m.isPlayerOwned()&&m.isInEconomy())return coop.colony.CoopColonyRecovery.Target.COLONY;
                return coop.colony.CoopColonyRecovery.Target.OCCUPIED;
            }
            public Object targetIdentity(String planet,String market){return market(planet,market);}
            public boolean reserveTarget(String planet,String market,String token){
                var m=market(planet,market);if(m==null||!(m.isPlanetConditionMarketOnly()&&!m.isPlayerOwned()&&!m.isInEconomy()
                        ||!m.isPlanetConditionMarketOnly()&&m.isPlayerOwned()&&m.isInEconomy()))return false;
                var memory=m.getMemoryWithoutUpdate();if(memory==null)return false;
                memory.set("$coop_colonyRecoveryIntent",token);return token.equals(memory.get("$coop_colonyRecoveryIntent"));
            }
            public boolean ownsReservation(String planet,String market,String token){
                var m=market(planet,market);return m!=null&&m.getMemoryWithoutUpdate()!=null
                        &&token.equals(m.getMemoryWithoutUpdate().get("$coop_colonyRecoveryIntent"));
            }
            @Override public boolean storageEmpty(String planetId, String marketId) {
                try {
                    MarketAPI colony = market(planetId, marketId);
                    if (colony == null || !colony.hasSubmarket(Submarkets.SUBMARKET_STORAGE)) return false;
                    SubmarketAPI locker = colony.getSubmarket(Submarkets.SUBMARKET_STORAGE);
                    if (locker == null || !Submarkets.SUBMARKET_STORAGE.equals(locker.getSpecId())) return false;
                    // Native storage has no shop roll. getCargo materializes the real locker only; never
                    // call updateCargoPrePlayerInteraction, captureSubmarketStock, classify or Math.round.
                    CargoAPI cargo = locker.getCargo();
                    if (cargo == null) return false;
                    var stacks = cargo.getStacksCopy();
                    if (stacks == null) return false;
                    for (CargoStackAPI stack : stacks) {
                        if (stack == null || !Float.isFinite(stack.getSize()) || stack.getSize() != 0f) return false;
                    }
                    var credits = cargo.getCredits();
                    if (credits == null || !Float.isFinite(credits.get()) || credits.get() != 0f) return false;
                    // Native cargo legitimately has a null uninitialized mothballed roster. Reuse the
                    // existing helper to materialize only that roster, then inspect it; never infer empty
                    // directly from null, never clear or replace an existing roster.
                    var fleet = marketRuntime.inventory().mothballedShips(cargo);
                    if (fleet == null) return false;
                    var members = fleet.getMembersListCopy();
                    return members != null && members.isEmpty();
                } catch (RuntimeException | LinkageError unavailable) {
                    return false;
                }
            }
            public boolean storageIsolatedDuringDock(String market) {
                return marketRuntime.storageIsolatedDuringDock(market);
            }
            public List<coop.colony.CoopColonyRecovery.Snapshot> colonies(String reporter){
                var out=new ArrayList<coop.colony.CoopColonyRecovery.Snapshot>();
                for(var m:playerColonies()){
                    var p=m.getPrimaryEntity();if(!(p instanceof PlanetAPI)||p.getId()==null)continue;
                    out.add(new coop.colony.CoopColonyRecovery.Snapshot(
                        CoopColonySync.captureFounded("baseline:"+p.getId(),reporter,p.getId(),m),
                        CoopColonyManagement.capture("baseline:"+p.getId(),reporter,m)));
                }
                return out;
            }
            public boolean apply(coop.colony.CoopColonyRecovery.Snapshot s){
                replayGuard.begin();
                try{return CoopColonySync.tryApplyToEngine(s.event(),s.management());}
                finally{replayGuard.end();}
            }
            public CampaignUIAPI ui(){var s=Global.getSector();return s==null?null:s.getCampaignUI();}
            public void notice(String text){var ui=ui();if(ui!=null)ui.addMessage(text);}
            public void stateCommitted(coop.colony.CoopColonyRecovery.Snapshot snapshot){
                if (isGuest()) {
                    // An exact receipt can describe an older native action in the durable FIFO.
                    // Keep the newer real local lifecycle kind; metadata is still acknowledged.
                    try {
                        var expected = snapshot.event().kind() == CoopColonySync.Kind.FOUNDED
                                ? coop.colony.CoopColonyRecovery.Target.COLONY : coop.colony.CoopColonyRecovery.Target.VACANT;
                        if (inspect(snapshot.event().planetId(), snapshot.event().marketId()) != expected) return;
                    } catch (RuntimeException | LinkageError unavailable) { return; }
                }
                colonySession.lifecycleLedger().observe(snapshot.event());
                String market = snapshot.event().marketId();
                marketRuntime.onColonyStateCommitted(market);
            }
            public void acceptedLive(coop.colony.CoopColonyRecovery.Snapshot s){
                // Only remote LIVE successful commit reaches this hook. A legacy import or baseline
                // is not a new founding, and local native capture continues its one existing tally.
                // Recovery invokes this once after a new LIVE authority commit. Historical event
                // counters can restart on one reloaded guest while H and other peers stay online.
                colonySession.lifecycleLedger().observe(s.event());
                tally(sink->sink.onColonyFounded(s.event().actingPlayerId()));
            }
        }));
        return colonySession.recovery();
    }


    /** Native colony management and shared replay/reporting capabilities, assembled once. */
    private final class MarketPorts implements CoopCampaignMarketRuntime.CampaignPort {
        public boolean active() { return isActive(); }
        public boolean isReplaying() { return replayGuard.isReplaying(); }
        public void begin() { replayGuard.begin(); }
        public void end() { replayGuard.end(); }
        public void baselineColonyManagement(MarketAPI market) {
            try { colonySession.managementDiff().onOpened(session.localPlayerId(), market); }
            catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCampaignReplicator.class,
                        "Failed to baseline colony management state on market open", ex);
            }
        }
        public void reportColonyManagement(MarketAPI market) { reportColonyMgmtOnClose(market); }
        public boolean blocksStorage(String marketId) { return colonyRecoveryBlocksMarket(marketId); }
        public boolean storageAuthorityConflicts(String marketId) {
            return isGuest() && colonyRecovery().storageAuthorityConflicts(marketId);
        }
        public void trade(String playerId, String marketId, long credits) {
            tally(sink -> sink.onTrade(playerId, marketId, credits));
        }
        public boolean emitWorldDelta(CoopWorldDelta.Kind kind, String entityId, String payload) {
            return CoopCampaignReplicator.this.emitWorldDelta(kind, entityId, payload);
        }
        public void emitWorldDeltaBaseline(CoopWorldDelta.Kind kind, String entityId, String payload) {
            CoopCampaignReplicator.this.emitWorldDeltaBaseline(kind, entityId, payload);
        }
    }
}
