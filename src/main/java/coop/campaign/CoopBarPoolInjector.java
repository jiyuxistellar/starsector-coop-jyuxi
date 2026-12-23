package coop.campaign;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.SpecBarEventCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;

import coop.util.CoopLog;

/**
 * Guest side of the Phase 12c bar pool: rebuild the pool-managed part of {@code PortsideBarData} from
 * the host's ordered snapshot.
 *
 * <p><b>Managed subset.</b> The guest's pool is split in two. Everything the host can replicate is
 * <em>managed</em> and is rebuilt on each snapshot, retaining unchanged native offers that still
 * own a visible option or active task. The intel-backed offers
 * ({@link CoopBarPoolCapture#isIntelBacked}) are <em>protected</em>: they carry a live intel
 * reference that cannot cross the wire, the guest generates its own from Phase 13's replicated base
 * intel, and they are never touched here. Membership is decided by class, not by remembering what we
 * injected — a guest-generated offer left over from before suppression armed is managed (and so gets
 * culled), which is exactly what "the guest generates no offers of its own" requires. The injected
 * ids are still tracked, but for diagnostics and for the no-op check, not for ownership.
 *
 * <p><b>Order is the point.</b> {@code BarCMD.showOptions} does {@code events.addAll(pool)} then
 * {@code Collections.shuffle(events, random)} with a {@code Random} seeded off the (synced)
 * {@code BarEventManager} seed. {@code shuffle}'s permutation depends only on the list size and that
 * random, so the same seed applied to a differently ordered list picks a different subset. The
 * snapshot is an ordered list and the rebuild appends in exactly that order.
 *
 * <p><b>Reconstruction, not deserialization.</b> A {@code PortsideBarEvent} is a code object. The
 * wire carries its id, its class simple name and one {@code long} content seed; this constructs a
 * fresh instance through the vanilla path ({@code new HubMissionBarEventWrapper(specId)} for missions,
 * a registered creator otherwise), overwrites the seed via {@link CoopBarSync}, and lets the guest's
 * own engine regenerate the person, cargo, prices and mission body around it.
 *
 * <p><b>Never registered as a creator.</b> Injected events go into {@code PortsideBarData} only, never
 * into {@code BarEventManager.barEventCreators} — the manager's orphan sweep deletes events that are
 * in {@code barEventCreators} but not in {@code active}, and an event it has never heard of is
 * invisible to that sweep. The cost is that {@code getCreatorFor} returns null for them, so accepting
 * one sets no creator timeout on the guest; the host's snapshot is authoritative for what exists, so
 * that bookkeeping is the host's anyway.
 */
public final class CoopBarPoolInjector {

    /** Discriminator for the one bar event whose id is a spec id rather than its own class name. */
    static final String MISSION_WRAPPER_KIND = "HubMissionBarEventWrapper";

    /** Native RC8 and Nex bar opening IDs audited from the corresponding *_optionBar rules. */
    private static final Set<String> STANDARD_BAR_OFFERS = Set.of(
            "cheapCom", "proCom", "hmdf", "dcom", "cpm", "cpc", "psb", "sShip", "ssat",
            "extr", "mcb", "ucb", "locrlf", "smug", "dhi", "dsp", "tabo", "seco", "hijack",
            "jabr", "ddro", "sitm", "nex_dcom", "nex_msb");

    /**
     * The seam the rebuild runs against, so the ordering and managed-subset logic is unit-testable
     * without an engine. {@link EnginePool} is the real implementation.
     */
    public interface PoolView {
        /** Class simple names of the events currently in the pool, in pool order. */
        List<String> eventKinds();

        /** Remove the pool event at {@code index} of the list {@link #eventKinds()} returned. */
        void removeAt(int index);

        /** Construct, seed, pin and append one offer. False when it could not be built. */
        boolean append(CoopMissionBoardSync.Entry entry);
    }

    /** What one rebuild did. */
    public record Rebuild(int removed, int kept, int injected, int failed) {
    }

    private String lastAppliedSignature;
    private Map<String, CoopMissionBoardSync.Entry> lastAppliedOffers = Map.of();
    /** Lazily probed event-id -> creator index; null means "not built for this session yet". */
    private Map<String, BarEventManager.GenericBarEventCreator> creatorsByEventId;

    /** Session (re)start: forget the creator index and force the next snapshot to rebuild. */
    public void reset() {
        lastAppliedSignature = null;
        lastAppliedOffers = Map.of();
        creatorsByEventId = null;
    }

    /**
     * Apply a host pool snapshot to the live sector. Returns null when nothing was done (not a bar
     * snapshot, no engine pool, or byte-identical to the last applied one).
     */
    public Rebuild apply(List<CoopMissionBoardSync.Entry> entries) {
        List<CoopMissionBoardSync.Entry> offers = injectable(entries);
        String signature = CoopBarPoolCapture.signature(offers);
        if (signature.equals(lastAppliedSignature)) {
            return null;
        }
        try {
            PortsideBarData data = PortsideBarData.getInstance();
            if (data == null || data.getEvents() == null) {
                return null;
            }
            EnginePool pool = new EnginePool(data, offers);
            Rebuild result = rebuild(pool, offers);
            pool.reconcileDialog();
            lastAppliedSignature = signature;
            Map<String, CoopMissionBoardSync.Entry> applied = new HashMap<>();
            for (var offer : offers) applied.put(offer.missionId(), offer);
            lastAppliedOffers = Map.copyOf(applied);
            CoopLog.info(CoopBarPoolInjector.class, "Coop guest rebuilt portside bar pool: removed="
                    + result.removed() + " keptIntelBacked=" + result.kept()
                    + " injected=" + result.injected() + " failed=" + result.failed());
            return result;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBarPoolInjector.class, "Failed to inject host portside bar pool", ex);
            return null;
        }
    }

    // ---- Pure rebuild logic (unit-tested through PoolView) -------------------------------------

    /**
     * Clear the managed subset, then append the snapshot in order. Removal walks backwards so the
     * indices handed to {@link PoolView#removeAt} stay valid against the list it reported.
     */
    static Rebuild rebuild(PoolView view, List<CoopMissionBoardSync.Entry> offers) {
        List<String> kinds = view.eventKinds();
        int removed = 0;
        for (int i = kinds.size() - 1; i >= 0; i--) {
            if (isManaged(kinds.get(i))) {
                view.removeAt(i);
                removed++;
            }
        }
        int injected = 0;
        int failed = 0;
        for (CoopMissionBoardSync.Entry entry : offers) {
            if (view.append(entry)) {
                injected++;
            } else {
                failed++;
            }
        }
        return new Rebuild(removed, kinds.size() - removed, injected, failed);
    }

    /** Managed = replicable = everything the host can rebuild for us. */
    static boolean isManaged(String eventClassSimpleName) {
        return !CoopBarPoolCapture.isIntelBacked(eventClassSimpleName);
    }

    /**
     * The snapshot entries this client should actually put in its pool, in snapshot order: bar
     * entries only, never an intel-backed class (defensive — the host does not send those), never a
     * claimed offer, and at most one per id because the engine guarantees one active event per
     * creator id.
     *
     * <p>Claimed means gone, whoever holds it. The partner's claims obviously must not be shown; our
     * own must not be re-shown either, because a claim is only ever raised <em>because</em> the local
     * player accepted the offer, and the acceptance already removed it from this pool. Letting the
     * holder's own claim through (which it did until 2026-09-04) meant the next snapshot re-injected
     * a mission this client had just accepted, and it could be accepted a second time.
     */
    static List<CoopMissionBoardSync.Entry> injectable(List<CoopMissionBoardSync.Entry> entries) {
        List<CoopMissionBoardSync.Entry> offers = new ArrayList<>();
        if (entries == null) {
            return offers;
        }
        Set<String> seen = new HashSet<>();
        for (CoopMissionBoardSync.Entry entry : entries) {
            if (entry == null || entry.sourceType() != CoopMissionBoardSync.SourceType.BAR) {
                continue;
            }
            if (CoopBarPoolCapture.isIntelBacked(entry.eventKind())) {
                continue;
            }
            if (entry.isClaimed()) {
                continue;
            }
            if (seen.add(entry.missionId())) {
                offers.add(entry);
            }
        }
        return offers;
    }

    // ---- Engine wiring -------------------------------------------------------------------------

    /** {@link PoolView} over the live {@code PortsideBarData}. */
    private final class EnginePool implements PoolView {
        private final PortsideBarData data;
        private final List<PortsideBarEvent> snapshot;
        private final List<String> injected = new ArrayList<>();

        private final Map<String, RetainedOffer> retained = new HashMap<>();
        private final Map<String, PortsideBarEvent> retainedPersonal = new HashMap<>();
        private final Map<HubMissionBarEventWrapper, ShownOffer> shown = new HashMap<>();
        private CoopActiveBarOffer active;
        private EnginePool(PortsideBarData data, List<CoopMissionBoardSync.Entry> offers) {
            this.data = data;
            this.snapshot = new ArrayList<>(data.getEvents());
            collectLiveOffers(offers);
        }
        private void collectLiveOffers(List<CoopMissionBoardSync.Entry> offers) {
            Map<String, CoopMissionBoardSync.Entry> incoming = new HashMap<>();
            for (var offer : offers) incoming.put(offer.missionId(), offer);
            for (var event : snapshot) {
                if (CoopPersonalBarOffer.isPersonal(event)) {
                    var entry = incoming.get(event.getBarEventId());
                    if (entry != null && Long.valueOf(entry.contentSeed()).equals(CoopBarSync.readEventSeed(event)))
                        retainedPersonal.put(event.getBarEventId(), event);
                    continue;
                }
                if (!(event instanceof HubMissionBarEventWrapper wrapper)) continue;
                var id = wrapper.getBarEventId();
                var visible = ShownOffer.capture(wrapper);
                if (visible != null) shown.put(wrapper, visible);
                var task = CoopActiveBarOffer.capture(currentDialog(), wrapper);
                if (task != null) active = task;
                var entry = incoming.get(id);
                if (entry == null || entry.contentSeed() == 0L || retained.containsKey(id)) continue;
                var previous = lastAppliedOffers.get(id);
                if (visible != null && matchesHost(wrapper, visible.market(), entry)) {
                    retained.put(id, new RetainedOffer(wrapper, visible, null));
                } else if (task != null && previous != null && matchesHost(wrapper, task.market(), entry)) {
                    retained.put(id, new RetainedOffer(wrapper, null, task));
                }
            }
        }

        private void reconcileDialog() {
            shown.forEach((wrapper, visible) -> visible.withdrawIfDetached(data, wrapper));
            if (active != null && !containsEvent(data, active.wrapper())) active.returnToBar(currentDialog());
        }

        @Override
        public List<String> eventKinds() {
            List<String> kinds = new ArrayList<>(snapshot.size());
            for (PortsideBarEvent event : snapshot) {
                kinds.add(event == null ? "" : event.getClass().getSimpleName());
            }
            return kinds;
        }

        @Override
        public void removeAt(int index) {
            PortsideBarEvent event = snapshot.get(index);
            if (event != null) {
                // removeEvent, not the list: it also drops the event from BarEventManager.active,
                // which is where a leftover guest-generated offer would otherwise linger.
                data.removeEvent(event);
            }
        }

        @Override
        public boolean append(CoopMissionBoardSync.Entry entry) {
            var carried = retained.get(entry.missionId());
            PortsideBarEvent event = carried != null && carried.stillOwned()
                    ? carried.wrapper() : retainedPersonal.get(entry.missionId());
            if (event == null) event = construct(entry);
            if (CoopPersonalBarOffer.isPersonal(event)) {
                var sector = Global.getSector();
                String owner = coop.career.CoopCareerIntel.activeLocalPlayer(sector);
                if (owner != null && CoopPersonalBarOffer.consumed(sector.getPersistentData(),
                        coop.seed.CoopSeedSync.currentCampaignId(), owner, entry.missionId(), entry.contentSeed())) return true;
            }
            if (event == null) {
                return false;
            }
            if (entry.contentSeed() != 0L) {
                CoopBarSync.writeEventSeed(event, entry.contentSeed());
            }
            if (!entry.marketId().isEmpty()) {
                MarketAPI pin = findMarket(entry.marketId());
                if (pin != null) {
                    // Re-apply the host's shownAt pin so an offer already tied to one market stays
                    // tied to it here (BaseBarEvent.shouldShowAtMarket rejects every other market).
                    event.wasShownAtMarket(pin);
                }
            }
            data.addEvent(event);
            injected.add(entry.missionId());
            return true;
        }
    }

    private static boolean matchesHost(HubMissionBarEventWrapper wrapper, MarketAPI market,
                                       CoopMissionBoardSync.Entry entry) {
        return MISSION_WRAPPER_KIND.equals(entry.eventKind())
                && (entry.marketId().isEmpty() || entry.marketId().equals(market.getId()))
                && Long.valueOf(entry.contentSeed()).equals(CoopBarSync.readEventSeed(wrapper));
    }

    private record RetainedOffer(HubMissionBarEventWrapper wrapper, ShownOffer shown, CoopActiveBarOffer active) {
        boolean stillOwned() {
            return shown == null ? active.ownsTask(currentDialog()) : shown.isVisible(wrapper);
        }
    }

    /** Unselected offers point at an initialized wrapper before the native bar sets an active person.
     * Record its exact button and lookup result before removal, then recheck ownership at append. */
    private record ShownOffer(InteractionDialogAPI dialog, BarCMD bar, SectorEntityToken target,
            MarketAPI market, Map<String, MemoryAPI> memory, HubMission mission, String option) {
        static ShownOffer capture(HubMissionBarEventWrapper wrapper) {
            try {
                var dialog = currentDialog();
                if (dialog == null || !(dialog.getPlugin() instanceof BarCMD bar)) return null;
                var target = dialog.getInteractionTarget();
                if (target == null || target instanceof CampaignFleetAPI) return null;
                var market = target.getMarket();
                var mission = wrapper.getMission();
                var memory = bar.getMemoryMap();
                if (market == null || wrapper.getShownAt() != market || mission == null
                        || mission.isMissionCreationAborted() || memory == null) return null;
                var option = displayedBarOption(dialog.getOptionPanel(), wrapper.getBarEventId());
                if (option == null || bar.getWrapperFor(option) != wrapper) return null;
                return new ShownOffer(dialog, bar, target, market, memory, mission, option);
            } catch (RuntimeException | LinkageError unavailable) { return null; }
        }

        void withdrawIfDetached(PortsideBarData pool, HubMissionBarEventWrapper wrapper) {
            try {
                if (!ownsPage() || containsEvent(pool, wrapper) || wrapper.getMission() != mission) return;
                var panel = dialog.getOptionPanel();
                if (panel != null) panel.removeOption(option);
                // Vanilla pool removal leaves the initialized mission and its giver references alive.
                wrapper.abortMission();
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBarPoolInjector.class, "Could not withdraw a replaced bar option", ex);
            }
        }

        boolean isVisible(HubMissionBarEventWrapper wrapper) {
            try {
                if (!ownsPage() || wrapper.getShownAt() != market || wrapper.getMission() != mission
                        || mission.isMissionCreationAborted()) return false;
                var panel = dialog.getOptionPanel();
                return panel != null && panel.hasOption(option);
            } catch (RuntimeException | LinkageError unavailable) { return false; }
        }

        private boolean ownsPage() {
            return currentDialog() == dialog && dialog.getPlugin() == bar && bar.getMemoryMap() == memory
                    && dialog.getInteractionTarget() == target && target.getMarket() == market;
        }
    }

    private static String displayedBarOption(OptionPanelAPI panel, String id) {
        if (panel == null || id == null) return null;
        if (STANDARD_BAR_OFFERS.contains(id)) {
            String option = id + "_startBar";
            return panel.hasOption(option) ? option : null;
        }
        return switch (id) {
            case "lpt" -> panel.hasOption("lpt_startBarRich") ? "lpt_startBarRich"
                    : panel.hasOption("lpt_startBarPoor") ? "lpt_startBarPoor" : null;
            case "avipt" -> panel.hasOption("avipt_textBar1") ? "avipt_textBar1" : null;
            case "motr" -> panel.hasOption("motr_textBar1") ? "motr_textBar1" : null;
            case "nex_bShip" -> panel.hasOption("nex_bShip_start") ? "nex_bShip_start" : null;
            default -> null;
        };
    }

    private static InteractionDialogAPI currentDialog() {
        var sector = Global.getSector();
        var ui = sector == null ? null : sector.getCampaignUI();
        return ui == null ? null : ui.getCurrentInteractionDialog();
    }

    private static boolean containsEvent(PortsideBarData pool, PortsideBarEvent event) {
        return pool.getEvents().stream().anyMatch(candidate -> candidate == event);
    }

    /** Capture while the native bar can still look up the live wrapper. Apply only after removal. */
    static Runnable onOfferRemoved(PortsideBarData pool, PortsideBarEvent event) {
        if (event instanceof HubMissionBarEventWrapper wrapper) {
            var active = CoopActiveBarOffer.capture(currentDialog(), wrapper);
            if (active != null) return () -> {
                if (!containsEvent(pool, wrapper)) active.returnToBar(currentDialog());
            };
            var shown = ShownOffer.capture(wrapper);
            if (shown != null) return () -> shown.withdrawIfDetached(pool, wrapper);
        }
        return () -> {};
    }

    /**
     * Build a fresh offer object for one snapshot entry through the vanilla construction paths.
     *
     * <p>{@code HubMissionBarEventWrapper} is special-cased because it is the one event whose
     * {@code getBarEventId()} is a {@code bar_events.csv} spec id rather than its own class name, so
     * the id is exactly the constructor argument. Everything else reports its class simple name, so
     * it is resolved through a creator that produces that class.
     */
    private PortsideBarEvent construct(CoopMissionBoardSync.Entry entry) {
        try {
            var personal = CoopPersonalBarOffer.create(entry);
            if (personal != null) return personal;
            if (MISSION_WRAPPER_KIND.equals(entry.eventKind())) {
                return new HubMissionBarEventWrapper(entry.missionId());
            }
            BarEventManager.GenericBarEventCreator creator = creatorIndex().get(entry.missionId());
            if (creator != null) {
                return creator.createBarEvent();
            }
            // Last resort: the id happens to name a spec directly (mod content that keeps its spec
            // id and class name in step).
            if (Global.getSettings() != null
                    && Global.getSettings().getBarEventSpec(entry.missionId()) != null) {
                return new SpecBarEventCreator(entry.missionId()).createBarEvent();
            }
            CoopLog.warn(CoopBarPoolInjector.class, "No creator for host bar offer id="
                    + entry.missionId() + " kind=" + entry.eventKind() + "; it will not be shown");
            return null;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBarPoolInjector.class,
                    "Failed to construct host bar offer id=" + entry.missionId(), ex);
            return null;
        }
    }

    /**
     * Event id -> creator, built once per session by asking every registered creator for one throwaway
     * event and reading its id.
     *
     * <p>There is no cheaper mapping available: a creator's own {@code getBarEventId()} is the
     * <em>creator's</em> class name ({@code LuddicFarmerBarEventCreator}) while {@code BarCMD} keys
     * off the <em>event's</em> ({@code LuddicFarmerBarEvent}), and a non-mission spec's id names
     * neither. The probe instances are discarded unbuilt — no mission is created and nothing is added
     * to any pool — and this runs once, on the first snapshot of a session.
     */
    private Map<String, BarEventManager.GenericBarEventCreator> creatorIndex() {
        if (creatorsByEventId != null) {
            return creatorsByEventId;
        }
        Map<String, BarEventManager.GenericBarEventCreator> index = new HashMap<>();
        try {
            BarEventManager manager = BarEventManager.getInstance();
            List<BarEventManager.GenericBarEventCreator> creators =
                    manager == null ? null : manager.getCreators();
            if (creators != null) {
                for (BarEventManager.GenericBarEventCreator creator : new ArrayList<>(creators)) {
                    indexCreator(index, creator);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBarPoolInjector.class, "Failed to index bar event creators", ex);
        }
        creatorsByEventId = index;
        CoopLog.info(CoopBarPoolInjector.class,
                "Coop guest indexed " + index.size() + " bar event creator(s) by event id");
        return creatorsByEventId;
    }

    private void indexCreator(Map<String, BarEventManager.GenericBarEventCreator> index,
                              BarEventManager.GenericBarEventCreator creator) {
        if (creator == null) {
            return;
        }
        try {
            PortsideBarEvent probe = creator.createBarEvent();
            if (probe == null) {
                return;
            }
            String id = probe.getBarEventId();
            if (id != null && !id.trim().isEmpty()) {
                index.putIfAbsent(id.trim(), creator);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.debug(CoopBarPoolInjector.class, "Bar event creator "
                    + creator.getClass().getSimpleName() + " could not be probed: " + ex);
        }
    }

    private static MarketAPI findMarket(String marketId) {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getEconomy() == null) {
            return null;
        }
        return sector.getEconomy().getMarket(marketId);
    }
}
