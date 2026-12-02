package coop.net;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.campaign.CoopCampaignReplicator;
import coop.combat.CoopBattleResult;
import coop.session.CoopSessionState;
import coop.stats.CoopSessionStats;
import coop.util.CoopLog;
import java.util.function.LongSupplier;

/** Campaign tally, sampling cadence and the owner's battle-loss snapshot for a single game session. */
final class CoopCampaignStatistics implements CoopCampaignReplicator.StatsSink {
    interface SessionAccess {
        boolean playable();
        boolean active();
        boolean peerProven();
        boolean reconnecting();
        String authenticatedPlayer(CoopMessages.Message message);
        void logSent(CoopMessages.Message message);
        SectorAPI sector();
        boolean blockingScreen(SectorAPI sector);
    }

    private final CoopNetService service;
    private final CoopSessionState sessionState;
    private final LongSupplier clockMillis;
    private final SessionAccess port;

    CoopCampaignStatistics(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                           SessionAccess port) {
        this.service = service;
        this.sessionState = sessionState;
        this.clockMillis = clockMillis;
        this.port = port;
    }

    void startBroadcastClock(long now) {
        nextStatsBroadcastAtMillis = now + STATS_BROADCAST_INTERVAL_MILLIS;
    }

    /** Host broadcast cadence; the same 30 s the guest snapshot uses, for the same reason. */
    private static final long STATS_BROADCAST_INTERVAL_MILLIS = 30_000L;
    /** How often the host samples positions, systems and the day count. Once a second is free. */
    private static final long STATS_SAMPLE_INTERVAL_MILLIS = 1_000L;
    private static final long STATS_NET_WORTH_INTERVAL_MILLIS = 30_000L;
    /** The live tally; loaded from the save on first use. See {@link #sessionStats()}. */
    private CoopSessionStats sessionStats;
    private long nextStatsSampleAtMillis;
    private long nextStatsBroadcastAtMillis;
    private long nextStatsNetWorthAtMillis;
    /** Day count carried out of the save, so a reload does not freeze the monotonic gauge. */
    private float statsDayOffset;
    /** {@code getTimestamp()} at the first sample after a load; 0 means "not taken yet". */
    private long statsBaseTimestamp;
    /** Distance anchors: {x, y, valid}. Primitive arrays because there are exactly two of them. */
    private final float[] hostTrack = new float[3];
    private final float[] guestTrack = new float[3];
    /** Last containing-location id per player, so a jump resets the anchor instead of counting. */
    private final java.util.Map<String, String> lastLocationIds = new java.util.HashMap<>();
    /** Campaign day the colonies-held gauge was last taken on; negative means never. */
    private float lastColonyCountDay = -1f;
    /** The peer's id, remembered across the disconnect that clears it; drives the "away" column. */
    private String lastRemotePlayerId = "";
    /** Fleet-member id to {@code name|hullClass}, captured when a coop battle starts. */
    private final java.util.Map<String, Hull> preBattleRoster = new java.util.LinkedHashMap<>();
    /** True between a battle concluding and the first frame with no screen open to diff on. */
    private boolean shipLossDiffPending;

    /**
     * The live tally, loaded from the save on first use.
     *
     * <p>Lazily rather than in the constructor: the pump is built during {@code onGameLoad}, and
     * reading {@code getPersistentData()} there would race the engine's own restore on some paths.
     * The first frame that asks is always after the sector is fully up.
     *
     * <p>Installing the intel page's source here rather than at construction is the same idea — the
     * page renders from whatever this returns, and a page pointed at a tally that was about to be
     * replaced by the saved one would show zeroes for a frame.
     */
    CoopSessionStats sessionStats() {
        if (sessionStats == null) {
            CoopSessionStats loaded = coop.stats.CoopSessionStatsStore.readFromCurrentSector();
            sessionStats = loaded == null ? new CoopSessionStats() : loaded;
            // Carry the saved day count forward: noteDaysElapsed is a monotonic gauge, so a reload
            // that restarted the base timestamp would otherwise freeze the counter at its old value
            // for however long the session had already run.
            statsDayOffset = sessionStats.daysElapsed();
            statsBaseTimestamp = 0L;
            coop.stats.CoopSessionStatsStore.publish(sessionStats);
            coop.ui.CoopSessionStatsIntel.setSource(() -> sessionStats, this::awayPlayerIds);
        }
        return sessionStats;
    }

    /**
     * Whose column renders as "away": the peer, while it is disconnected or inside a reconnect grace
     * window. Read from a remembered id because {@code sessionState.remotePlayerId()} is cleared by
     * the very disconnect that makes the peer away, so reading it live would always answer "nobody".
     */
    private java.util.Set<String> awayPlayerIds() {
        String remote = lastRemotePlayerId;
        if (remote == null || remote.isEmpty()) {
            return java.util.Set.of();
        }
        boolean present = service.isConnected() && !port.reconnecting();
        return present ? java.util.Set.of() : java.util.Set.of(remote);
    }

    /**
     * Campaign days since this tally started, on the one scale everything in {@link
     * coop.stats.CoopSessionStats} shares (the days-elapsed gauge and every ship-loss entry's day).
     *
     * <p>Built from a base {@code getTimestamp()} plus the offset carried out of the save rather than
     * from an absolute campaign day, because there is no absolute-day API that survives a cycle
     * rollover without hand-rolling the calendar arithmetic.
     */
    private float statsDay() {
        try {
            SectorAPI sector = port.sector();
            if (sector == null || sector.getClock() == null) {
                return statsDayOffset;
            }
            if (statsBaseTimestamp == 0L) {
                statsBaseTimestamp = sector.getClock().getTimestamp();
                return statsDayOffset;
            }
            return statsDayOffset + Math.max(0f, sector.getClock().getElapsedDaysSince(statsBaseTimestamp));
        } catch (RuntimeException | LinkageError ex) {
            return statsDayOffset;
        }
    }

    /**
     * Frame entry for the tally. Both roles run it — the guest needs the intel page's source
     * installed and its own received copy stored — but only the host samples and broadcasts.
     */
    void tickSessionStats(long now) {
        if (service.role() == CoopConnectionRole.NONE && sessionStats == null) {
            // Solo, or a campaign that has not started coop yet. The stats page hides itself while no
            // source is installed, and that is the whole solo-load answer -- creating the tally here
            // would put an empty "Coop Stats" entry in the intel screen of a campaign that has never
            // had a session. Once a role exists the tally stays for the life of the pump, so an ended
            // session keeps its counters and its page.
            return;
        }
        CoopSessionStats stats = sessionStats();
        String remote = sessionState.remotePlayerId();
        if (remote != null && !remote.isEmpty()) {
            lastRemotePlayerId = remote;
        }
        if (now >= nextStatsSampleAtMillis) {
            nextStatsSampleAtMillis = now + STATS_SAMPLE_INTERVAL_MILLIS;
            // Ahead of the playable gate, because the failure this covers is a save, not a session:
            // both intel entries are removed by beforeGameSave and re-added by afterGameSave, so a
            // throw in between leaves the player with no coop pages at all until the next load. Two
            // map lookups a second, and the registration itself only runs when one is missing.
            reRegisterMissingIntelPages();
            samplePlayableSession(stats, now);
        }
        if (port.playable()) {
            maybeSendSessionStats(now, false);
        }
    }

    private void samplePlayableSession(CoopSessionStats stats, long now) {
        if (!port.playable()) return;
        if (service.role() == CoopConnectionRole.HOST) sampleHostStats(stats, now);
        else settleGuestShipLosses(stats);
    }

    /** Guest half of the ship-loss diff; the host does this inside {@link #sampleHostStats}. */
    private void settleGuestShipLosses(CoopSessionStats stats) {
        try {
            SectorAPI sector = port.sector();
            if (sector == null) {
                return;
            }
            maybeSettleShipLosses(stats, sector, statsDay());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not settle the guest's hull losses", ex);
        }
    }

    /**
     * Re-adds either coop intel entry if it is not on the intel manager. A map lookup per entry per
     * second; the registration itself only runs when something is actually missing.
     */
    private void reRegisterMissingIntelPages() {
        try {
            SectorAPI sector = port.sector();
            if (sector == null) {
                return;
            }
            com.fs.starfarer.api.campaign.comm.IntelManagerAPI manager = sector.getIntelManager();
            if (manager == null) {
                return;
            }
            if (isIntelMissing(manager, coop.ui.CoopSessionIntel.class)) {
                coop.ui.CoopSessionIntel.ensureRegistered(sector);
            }
            if (isIntelMissing(manager, coop.ui.CoopSessionStatsIntel.class)) {
                coop.ui.CoopSessionStatsIntel.ensureRegistered(sector);
            }
            if (isIntelMissing(manager, coop.ui.CoopNexerelinCommandIntel.class)) coop.ui.CoopNexerelinCommandIntel.ensureRegistered(sector);
            if (isIntelMissing(manager, coop.ui.CoopNexerelinOperationsIntel.class)) {
                coop.ui.CoopNexerelinOperationsIntel.ensureRegistered(sector);
            }
        } catch (RuntimeException | LinkageError ex) {
            // An intel manager that will not answer is not a reason to lose the frame.
        }
    }

    private static boolean isIntelMissing(com.fs.starfarer.api.campaign.comm.IntelManagerAPI manager,
                                          Class<?> type) {
        java.util.List<com.fs.starfarer.api.campaign.comm.IntelInfoPlugin> found = manager.getIntel(type);
        return found == null || found.isEmpty();
    }

    /**
     * The once-per-second host sample: the gauges and the two per-frame-shaped counters (distance,
     * systems, time flown together) that would cost a frame's work to measure at 60 Hz and cost
     * nothing at 1 Hz. Every engine call is wrapped; a sample that fails is skipped, not retried.
     */
    private void sampleHostStats(CoopSessionStats stats, long now) {
        try {
            // The roster. notePlayer is add-or-rename, so calling it every second is idempotent by
            // construction, and doing it here rather than at session start is what makes the columns
            // survive a reload with no separate restore step.
            String hostId = sessionState.localPlayerId();
            if (hostId != null && !hostId.isEmpty()) {
                stats.notePlayer(hostId, sessionState.localName());
            }
            String guestId = sessionState.remotePlayerId();
            if (guestId != null && !guestId.isEmpty()) {
                stats.notePlayer(guestId, sessionState.remoteName());
            }

            stats.noteDaysElapsed(statsDay());

            SectorAPI sector = port.sector();
            if (sector == null) {
                return;
            }
            com.fs.starfarer.api.campaign.CampaignFleetAPI hostFleet = sector.getPlayerFleet();
            com.fs.starfarer.api.campaign.CampaignFleetAPI guestMirror =
                    coop.fleet.CoopGuestMirrorHandle.current();

            String hostLocation = sampleFleet(stats, hostId, hostFleet, hostTrack);
            String guestLocation = sampleFleet(stats, guestId, guestMirror, guestTrack);

            // "Together" = the same containing location, for v1. The spec allows "or within mutual
            // sensor range"; same-location is the half that needs no per-frame range maths and no
            // agreement about whose sensor strength counts, and in a game where a system is the unit
            // of shared activity it is also the half a player would recognise. Mutual-sensor-range is
            // recorded as the refinement, not built.
            //
            // The credit is a wall second of *flying*, so a stopped clock earns nothing: the sample
            // is on a wall-clock cadence, and without this gate twenty minutes parked in a market
            // screen (shared pause, both fleets frozen in the same system) added twenty minutes of
            // "flown together" to a stat whose own card reads as time in flight.
            if (hostLocation != null && hostLocation.equals(guestLocation) && !sector.isPaused()) {
                stats.noteTogether(STATS_SAMPLE_INTERVAL_MILLIS / 1000f);
            }

            if (now >= nextStatsNetWorthAtMillis) {
                nextStatsNetWorthAtMillis = now + STATS_NET_WORTH_INTERVAL_MILLIS;
                sampleHostNetWorth(stats, hostId, sector);
            }

            float day = statsDay();
            if (lastColonyCountDay < 0f || day - lastColonyCountDay >= 1f) {
                lastColonyCountDay = day;
                stats.noteColoniesHeld(countPlayerFactionMarkets(sector));
            }

            maybeSettleShipLosses(stats, sector, day);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop session stats sample failed", ex);
        }
    }

    /**
     * Distance and systems-visited for one fleet. Returns the fleet's containing-location id, or null
     * when there is no fleet to sample.
     *
     * <p>The distance anchor is reset (not differenced) whenever the containing location changes: a
     * jump into hyperspace moves a fleet thousands of units in one frame in a different coordinate
     * space, and counting that as travel would make the number meaningless.
     */
    private String sampleFleet(CoopSessionStats stats, String playerId,
                               com.fs.starfarer.api.campaign.CampaignFleetAPI fleet,
                               float[] anchor) {
        if (fleet == null || playerId == null || playerId.isEmpty()) {
            return null;
        }
        com.fs.starfarer.api.campaign.LocationAPI location = fleet.getContainingLocation();
        String locationId = location == null ? null : location.getId();
        if (locationId != null && !locationId.isEmpty()) {
            stats.noteSystemVisited(playerId, locationId);
        }
        org.lwjgl.util.vector.Vector2f position = fleet.getLocation();
        if (position == null) {
            return locationId;
        }
        boolean sameLocation = locationId != null && locationId.equals(lastLocationIds.get(playerId));
        if (sameLocation && anchor[2] != 0f) {
            float dx = position.x - anchor[0];
            float dy = position.y - anchor[1];
            stats.noteDistance(playerId, (float) Math.sqrt(dx * dx + dy * dy));
        }
        anchor[0] = position.x;
        anchor[1] = position.y;
        anchor[2] = 1f;
        lastLocationIds.put(playerId, locationId == null ? "" : locationId);
        return locationId;
    }

    /**
     * Net worth, as liquid credits, for both players.
     *
     * <p>There is no net-worth API in 0.98a, and the two obvious extensions — summing
     * {@code FleetMemberAPI.getBaseValue()} and cargo base values — are only available for the host's
     * own fleet: the guest half arrives as {@code GUEST_SNAPSHOT}, which carries credits and hull ids
     * but no valuations. Measuring the two columns differently would be worse than measuring both
     * narrowly, so both are credits and the page's footer says so.
     */
    private void sampleHostNetWorth(CoopSessionStats stats, String hostId, SectorAPI sector) {
        if (hostId == null || hostId.isEmpty()) {
            return;
        }
        try {
            if (sector.getPlayerFleet() != null && sector.getPlayerFleet().getCargo() != null
                    && sector.getPlayerFleet().getCargo().getCredits() != null) {
                stats.noteNetWorth(hostId,
                        (long) sector.getPlayerFleet().getCargo().getCredits().get());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not read the host's credits for the stats page", ex);
        }
    }

    /** How many markets the shared player faction holds right now; the colonies-held gauge. */
    private int countPlayerFactionMarkets(SectorAPI sector) {
        try {
            if (sector.getEconomy() == null) {
                return 0;
            }
            int held = 0;
            for (com.fs.starfarer.api.campaign.econ.MarketAPI market : sector.getEconomy().getMarketsCopy()) {
                if (market != null && market.isPlayerOwned()) {
                    held++;
                }
            }
            return held;
        } catch (RuntimeException | LinkageError ex) {
            return (int) sessionStats().coloniesHeldTeam();
        }
    }

    /**
     * Host broadcast of the whole tally on the {@code GUEST_SNAPSHOT} cadence, plus one immediately
     * after the lobby releases so the page is populated from the first minute of play rather than
     * from the first 30-second boundary.
     *
     * @param force true for the post-release send, which ignores the interval
     */
    void maybeSendSessionStats(long now, boolean force) {
        if (service.role() != CoopConnectionRole.HOST || !service.isConnected()
                || !port.peerProven()
                || !port.active() || sessionState.sessionId() == null) {
            return;
        }
        if (!force && now < nextStatsBroadcastAtMillis) {
            return;
        }
        nextStatsBroadcastAtMillis = now + STATS_BROADCAST_INTERVAL_MILLIS;
        try {
            CoopMessages.Message message = CoopMessages.sessionStats(sessionState.sessionId(),
                    service.nextSeq(), now,
                    coop.stats.CoopSessionStatsCodec.encodePayload(sessionStats()));
            service.send(message);
            port.logSent(message);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not send SESSION_STATS", ex);
        }
    }

    /**
     * Guest: replace the local copy with the host's. Wholesale, not merged — the host is the only
     * tallier, so anything the guest holds is a strictly older copy of the same thing.
     */
    void handleSessionStats(CoopMessages.Message message) {
        // net-fix-4: the session gate the default dispatch arm applies to every other campaign
        // message. SESSION_STATS and SHIP_LOST are routed around it by their own switch arms, so
        // they have to carry it themselves.
        if (service.role() != CoopConnectionRole.GUEST || !port.active()) {
            return;
        }
        try {
            CoopSessionStats received =
                    coop.stats.CoopSessionStatsCodec.decodePayload(message.payloadJson());
            sessionStats = received;
            statsDayOffset = received.daysElapsed();
            statsBaseTimestamp = 0L;
            coop.stats.CoopSessionStatsStore.publish(received);
            coop.ui.CoopSessionStatsIntel.setSource(() -> sessionStats, this::awayPlayerIds);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply SESSION_STATS", ex);
        }
    }

    /**
     * Host: one hull the guest reported losing.
     *
     * <p>net-fix-4: gated three ways, because this arm of the dispatch switch bypasses the default
     * arm's {@code port.active()} check and the host's listener is open to the Internet.
     * Any client that completes a TCP connect could otherwise send a well-formed SHIP_LOST and have
     * {@code CoopSessionStats.player(id)} mint a column for a name it chose, indefinitely.
     */
    void handleShipLost(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || !port.active()) {
            return;
        }
        try {
            CoopMessages.ShipLost loss = CoopMessages.parseShipLost(message);
            String authenticatedPlayerId = port.authenticatedPlayer(message);
            if (authenticatedPlayerId == null) {
                CoopLog.warn(CoopNetPump.class, "Coop ignoring SHIP_LOST from an unproven or unregistered peer"
                        + " senderId=" + (message == null ? "" : message.senderId()));
                return;
            }
            if (!authenticatedPlayerId.equals(loss.playerId().trim())) {
                CoopLog.warn(CoopNetPump.class, "Coop ignoring SHIP_LOST whose claimed playerId does not match"
                        + " authenticated sender (bodyPlayerId=" + loss.playerId()
                        + ", senderId=" + authenticatedPlayerId + ")");
                return;
            }
            // Every connected guest has its own registered identity. Tie the loss record to that
            // authenticated sender rather than allowing the primary remotePlayerId (or an arbitrary
            // other roster id) to stand in for all guests. Host remains the sole stats authority.
            sessionStats().noteShipLost(authenticatedPlayerId, loss.hullName(), loss.hullClass(),
                    loss.systemName(), loss.day(), loss.cause());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply SHIP_LOST", ex);
        }
    }

    // ---- Phase 21 ship-loss detection --------------------------------------------------------------

    /**
     * Roster snapshot taken when a coop battle starts, so the hulls that are gone when it settles can
     * be named.
     *
     * <p><b>Why a battle-scoped diff and not a continuous one.</b> A fleet loses members for half a
     * dozen reasons that are not losses — sold, stored, mothballed, scuttled, transferred — and a
     * continuous watcher would have to tell them apart. Between "a battle began" and "the battle
     * settled" there is only one reason a hull can vanish, and the bridge already tells both roles
     * when those two moments are ({@code CoopBattleBridge.BattleFleetListener}).
     */
    void captureRosterBeforeBattle() {
        try {
            SectorAPI sector = port.sector();
            if (sector == null || sector.getPlayerFleet() == null
                    || sector.getPlayerFleet().getFleetData() == null) {
                return;
            }
            if (shipLossDiffPending) {
                // A second battle beginning before the first one settled (a chained engagement, or a
                // recovery screen that outlived the arming frame). Settling first is what keeps the
                // first battle's losses; the old unconditional clear threw them away.
                shipLossDiffPending = false;
                settleShipLosses(sessionStats(), sector, statsDay());
            }
            preBattleRoster.clear();
            for (com.fs.starfarer.api.fleet.FleetMemberAPI member
                    : sector.getPlayerFleet().getFleetData().getMembersListCopy()) {
                if (member == null || member.getId() == null) {
                    continue;
                }
                preBattleRoster.put(member.getId(), describeHull(member));
            }
            shipLossDiffPending = false;
        } catch (RuntimeException | LinkageError ex) {
            preBattleRoster.clear();
        }
    }

    /** Arms the diff; the settle itself waits for a frame with no screen open (see below). */
    void armShipLossDiff() {
        shipLossDiffPending = !preBattleRoster.isEmpty();
    }

    /**
     * Takes the diff, but only on a frame where no blocking screen is open.
     *
     * <p>Post-battle salvage <em>recovers</em> hulls, and the recovery screen is the player deciding
     * which ones. Diffing while it is up would report every recoverable hull as lost and then never
     * take it back. Waiting for the screen to close costs a second of latency on a cosmetic counter
     * and removes the whole class of false positives.
     */
    private void maybeSettleShipLosses(CoopSessionStats stats, SectorAPI sector, float day) {
        if (!shipLossDiffPending || port.blockingScreen(sector)) {
            return;
        }
        shipLossDiffPending = false;
        settleShipLosses(stats, sector, day);
    }

    private void settleShipLosses(CoopSessionStats stats, SectorAPI sector, float day) {
        try {
            if (preBattleRoster.isEmpty() || sector.getPlayerFleet() == null
                    || sector.getPlayerFleet().getFleetData() == null) {
                return;
            }
            java.util.Set<String> survivors = new java.util.HashSet<>();
            for (com.fs.starfarer.api.fleet.FleetMemberAPI member
                    : sector.getPlayerFleet().getFleetData().getMembersListCopy()) {
                if (member != null && member.getId() != null) {
                    survivors.add(member.getId());
                }
            }
            String playerId = sessionState.localPlayerId();
            com.fs.starfarer.api.campaign.LocationAPI location =
                    sector.getPlayerFleet().getContainingLocation();
            String systemName = location == null ? "" : location.getName();
            for (java.util.Map.Entry<String, Hull> entry : preBattleRoster.entrySet()) {
                if (survivors.contains(entry.getKey())) {
                    continue;
                }
                String hullName = entry.getValue().name();
                String hullClass = entry.getValue().hullClass();
                if (service.role() == CoopConnectionRole.HOST) {
                    // Dedup guarantee: the roster map is cleared below, so each captured member can
                    // be reported at most once per battle.
                    stats.noteShipLost(playerId, hullName, hullClass, systemName, day, "battle");
                } else {
                    sendShipLost(playerId, hullName, hullClass, systemName, day);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not settle the post-battle hull losses", ex);
        } finally {
            preBattleRoster.clear();
        }
    }

    private void sendShipLost(String playerId, String hullName, String hullClass, String systemName,
                              float day) {
        if (!service.isConnected() || sessionState.sessionId() == null) {
            return;
        }
        try {
            CoopMessages.Message message = CoopMessages.shipLost(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), playerId, hullName, hullClass,
                    systemName, day, "battle");
            service.send(message);
            port.logSent(message);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not send SHIP_LOST", ex);
        }
    }

    /**
     * One captured hull, as two fields.
     *
     * <p>Two fields and not one {@code "name|class"} string: a player is perfectly entitled to name a
     * ship {@code ISS Bar|Baz}, and the old join-then-split reported that as the hull class "Baz".
     */
    private record Hull(String name, String hullClass) {
        private Hull {
            name = name == null ? "" : name;
            hullClass = hullClass == null ? "" : hullClass;
        }
    }

    private static Hull describeHull(com.fs.starfarer.api.fleet.FleetMemberAPI member) {
        String name = "";
        String hullClass = "";
        try {
            name = member.getShipName() == null ? "" : member.getShipName();
            if (member.getHullSpec() != null) {
                hullClass = member.getHullSpec().getHullName() == null
                        ? "" : member.getHullSpec().getHullName();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A member the engine will not describe still counts as a hull; it just goes unnamed.
        }
        return new Hull(name, hullClass);
    }

    /**
     * Host: one finished battle, from either engine.
     *
     * <p>Dedup guarantee: called only when {@code battleResultReconciler.apply} returned true, and
     * that method is the mod's battle-id ledger — a repeat of the same {@code battleId} (a resend, a
     * host applying its own result twice) returns false and never reaches here.
     */
    void noteBattleForStats(CoopBattleResult result) {
        try {
            String outcome = result.outcome() == null
                    ? "" : result.outcome().toUpperCase(java.util.Locale.ROOT);
            boolean won = outcome.contains("WIN") || outcome.contains("VICTOR");
            sessionStats().noteBattle(result.engagingPlayerId(), won);
            sessionStats().noteFleetsDestroyed(result.destroyedFleetIds().size());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not tally a battle result", ex);
        }
    }

    @Override
    public void onTrade(String playerId, String marketId, long netCredits) {
        hostTally(stats -> stats.noteTrade(playerId, marketId, netCredits));
    }

    @Override
    public void onMissionClaimed(String playerId) {
        hostTally(stats -> stats.noteMissionClaimed(playerId));
    }

    @Override
    public void onSalvageConsumed() {
        hostTally(CoopSessionStats::noteSalvage);
    }

    @Override
    public void onColonyFounded(String playerId) {
        hostTally(stats -> stats.noteColonyFounded(playerId));
    }


    /** Runs a tally on the host only, wrapped: a cosmetic counter must never fail a frame. */
    private void hostTally(java.util.function.Consumer<coop.stats.CoopSessionStats> tally) {
        if (service.role() != CoopConnectionRole.HOST) {
            return;
        }
        try {
            tally.accept(sessionStats());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop session stats tally failed", ex);
        }
    }
}
