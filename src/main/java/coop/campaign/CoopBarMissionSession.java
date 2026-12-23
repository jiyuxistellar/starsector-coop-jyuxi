package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import coop.career.CoopRegionalBountyIntel;
import coop.util.CoopLog;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Owns one reusable mission/bar session; wire admission, claims and reward tally remain coordinated outside. */
final class CoopBarMissionSession {
    private final CoopMissionBoardSync board = new CoopMissionBoardSync();
    private final CoopBarPoolCapture capture = new CoopBarPoolCapture();
    private final CoopBarPoolInjector injector = new CoopBarPoolInjector();
    private final CoopBarAcceptanceWatcher acceptance = new CoopBarAcceptanceWatcher();
    private final Consumer<List<CoopMissionBoardSync.Entry>> rebuildPool;
    private Consumer<HubMission> acceptedObserver = mission -> {};
    private long lastPoolPollMillis;
    private long nextHostBountySync;
    private long lastHostBountySequence = Long.MIN_VALUE;

    CoopBarMissionSession() { rebuildPool = injector::apply; }

    /** Native pool writes are replaceable without inheriting or booting a complete game runtime. */
    CoopBarMissionSession(Consumer<List<CoopMissionBoardSync.Entry>> rebuildPool) {
        this.rebuildPool = Objects.requireNonNull(rebuildPool);
    }

    CoopMissionBoardSync board() { return board; }
    CoopBarPoolCapture capture() { return capture; }
    CoopBarAcceptanceWatcher acceptance() { return acceptance; }

    void setAcceptedObserver(Consumer<HubMission> observer) { acceptedObserver = Objects.requireNonNull(observer); }

    void observeAcceptedMission(String id) {
        var handle = acceptance.rollbackHandle(id);
        if (handle instanceof HubMissionBarEventWrapper wrapper) {
            try { acceptedObserver.accept(wrapper.getMission()); }
            catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBarMissionSession.class, "Coop mission reward enrollment deferred id=" + id, ex);
            }
        }
    }

    boolean poolPollDue(long nowMillis, long intervalMillis) {
        if (nowMillis - lastPoolPollMillis < intervalMillis) return false;
        lastPoolPollMillis = nowMillis;
        return true;
    }

    void forceResendPool() { capture.reset(); lastPoolPollMillis = 0L; }

    /** Offers must already be selected before acceptance is drained, matching the original protocol. */
    void rebuildOffers(List<CoopMissionBoardSync.Entry> offers, Runnable drainLocalAcceptance) {
        drainLocalAcceptance.run();
        rebuildPool.accept(offers);
        acceptance.resync();
    }

    void resetPoolForRegistration() { resetPoolBaseline(); lastPoolPollMillis = 0L; }
    void resetPoolForTeardown() { lastPoolPollMillis = 0L; resetPoolBaseline(); }

    private void resetPoolBaseline() {
        capture.reset();
        injector.reset();
        acceptance.reset();
    }

    // This is later than resetPoolForTeardown in the original full teardown sequence.
    void clearClaimsForSessionEnd() { board.clear(); }

    boolean bountyPollDue(long nowMillis) {
        if (nowMillis < nextHostBountySync) return false;
        nextHostBountySync = nowMillis + 5000;
        return true;
    }

    void rearmBountyPoll() { nextHostBountySync = 0; }

    void applyBountySnapshot(SectorAPI sector, long sequence, String descriptions, String regional) {
        if (sequence <= lastHostBountySequence || sector == null || sector.getIntelManager() == null) return;
        var individual = CoopHostBountySync.decode(descriptions);
        if (!regional.isEmpty()) CoopRegionalBountyIntel.reconcile(sector, regional);
        CoopHostBountySync.reconcile(sector, individual);
        lastHostBountySequence = sequence;
    }

    void clearHostBounties(SectorAPI sector) {
        rearmBountyPoll();
        lastHostBountySequence = Long.MIN_VALUE;
        CoopHostBountySync.clear(sector);
        CoopRegionalBountyIntel.clear(sector);
    }
}
