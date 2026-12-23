package coop.fleet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.seed.CoopSeedSync;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Guest-side registry of NPC fleet mirrors keyed by host {@code coopFleetId} (Phase 9). Reconciles
 * idempotently against the full {@code NPC_FLEET_SET} (create mirrors present in the host set but
 * missing locally; dispose mirrors absent from the host set) and routes {@code NPC_FLEET_MOTION}
 * records to the matching mirror. Re-applying the same set is a no-op.
 *
 * <p>The mirror factory is injected so the reconcile logic can be unit-tested without the engine; in
 * production it creates {@link CoopFleetMirror} instances.
 *
 * <h2>Phase 15: the post-battle resurrection window</h2>
 * The guest fights a <em>mirror</em>, so a fleet it destroys dies locally while the host's set still
 * reports it alive at full strength. Between the guest's battle ending and the host rebroadcasting a
 * reconciled {@code NPC_FLEET_SET} there is a real window — the encounter dialog's recovery/salvage
 * screens, the {@code BATTLE_RESULT} round trip, the host's 1 s set cadence — in which any set
 * arriving for an unrelated reason would call {@code applySnapshot} and cheerfully <em>recreate the
 * fleet the player just killed</em>, at full roster.
 *
 * <p>The fix is a per-fleet freeze. {@link #markPendingReconcile} is called the moment the battle
 * ends (from the battle bridge's concluded hook, before the result is even built) and, while the mark
 * stands, {@link #applySet} skips {@code applySnapshot} for that id without disposing its entry. The
 * mark is released the first time any of these happens:
 * <ul>
 *   <li>the id is <b>absent</b> from an incoming set — the host confirmed the kill, so the entry is
 *       disposed like any other departure;</li>
 *   <li>the id arrives with a <b>different {@code fleetHash}</b> than it had when the mark went on —
 *       the host applied the reported post-battle roster, so this snapshot is the truth and is
 *       applied;</li>
 *   <li>{@link #PENDING_RECONCILE_TIMEOUT_MILLIS} elapses since the <em>last</em> mark — the result
 *       was lost (disconnect), and the host's authoritative state legitimately resurrects the
 *       unreported kill, exactly as the Phase 14 disconnect rule says it should. A freeze can never
 *       become permanent divergence. The battle bridge re-marks on a ~2 s cadence for as long as the
 *       fight and then the post-battle dialog actually last (a player can browse salvage for
 *       minutes), so in practice the timeout only starts counting once the bridge stops renewing —
 *       i.e. once the result has been sent or genuinely abandoned. The timeout is checked
 *       <b>every frame</b> by {@link #expirePendingReconcile} rather than only when the next set
 *       happens to arrive: the host sends {@code NPC_FLEET_SET} only when its structural hash
 *       changes, so a freeze whose release depended on set arrival could outlive the timeout
 *       indefinitely. On expiry the mark is dropped and the most recent snapshot the freeze skipped
 *       (if any) is applied, so the mirror lands on the host's state immediately instead of waiting
 *       for the host's set to change.</li>
 * </ul>
 *
 * <p>The freeze costs nothing visually: the 10 Hz {@code NPC_FLEET_MOTION} datagrams are deliberately
 * <em>not</em> gated by it, and they carry position/velocity without touching the roster, so a
 * surviving mirror keeps moving normally while its roster waits. A destroyed mirror has no fleet left
 * for motion to drive and its {@code applyMotion} no-ops on its own.
 *
 * <h2>2026-09-13: the open-encounter-dialog hold</h2>
 * A second, unrelated window needs the same treatment, for the opposite reason: not "the host has not
 * caught up" but "the host caught up at the worst possible instant". When an NPC fleet engages the
 * guest, vanilla inflates that fleet on the host as it commits to the encounter, so its structural
 * {@code fleetHash} changes <em>while the guest's encounter dialog is opening</em>. The guest then
 * tore down and rebuilt the mirror's roster underneath the open dialog, and the dialog — which is
 * holding a reference to the fleet it opened on, and which keeps the world paused — showed every ship
 * at 0% CR. {@link CoopFleetMirror#syncRosterNow} makes the rebuilt roster read correctly, and
 * {@code CoopNpcFleetReplicator} stops the host-side hash flip at the source; this hold is the third
 * leg, and the only one that covers <em>any</em> structural change arriving mid-dialog, whatever
 * caused it.
 *
 * <p>The rule is narrow: while the local player's interaction target is a mirror, only that one
 * mirror holds, only snapshots whose {@code fleetHash} differs from the last applied one hold
 * (health/CR/hull/position updates still land, because they are what keeps the dialog honest), and
 * the hold breaks after {@link #DIALOG_HOLD_CAP_MILLIS} whatever the dialog is doing. The latest held
 * snapshot is applied the moment the dialog closes, so a mirror can never be left behind the host.
 */
public final class CoopFleetMirrorRegistry {
    private static final String DIKTAT_RECIPIENTS = "coop.diktatNativeRecipients.v1";
    private static final String DIKTAT_MARKER = "$coopDiktatNativeRecipient";
    private static final String DIKTAT_TERMINAL = "TERMINAL";
    private static final int MAX_DIKTAT_ROSTER = 512;

    /**
     * How long a mirror may stay frozen after the battle bridge's <em>last</em> re-mark. The bridge
     * renews the mark on a ~2 s cadence through the whole fight and the post-battle dialog, so this
     * does not need to outlast a slow salvage screen — it only needs to cover the {@code
     * BATTLE_RESULT} round trip after the dialog closes, with a wide margin for a lost result
     * (disconnect) to thaw into the documented Phase 14 resurrection behavior.
     */
    static final long PENDING_RECONCILE_TIMEOUT_MILLIS = 60000L;

    /**
     * The safety cap on the open-dialog structural hold (2026-09-13). A dialog the player leaves open
     * — walked away from the keyboard mid-encounter — must not be able to pin a mirror off the host's
     * state indefinitely; five minutes is far longer than any encounter dialog and far shorter than
     * "forever". On expiry the held snapshot applies exactly as it would on close.
     */
    static final long DIALOG_HOLD_CAP_MILLIS = 300_000L;

    private final Supplier<? extends CoopNpcMirror> mirrorFactory;
    private final LongSupplier clockMillis;
    private final Map<String, CoopNpcMirror> mirrors = new LinkedHashMap<>();
    private final Map<String, CampaignFleetAPI> authorizedDiktatRecipients = new HashMap<>();
    private SectorAPI diktatSector;
    private record CombatPatrol(String id, CampaignFleetAPI fleet, String encounter, String round, long revision) {}
    private CombatPatrol combatPatrol;
    private boolean releasingCombatPatrol;

    public boolean reserveCombatPatrol(String id, CampaignFleetAPI fleet, String encounter, String round, long revision) {
        return reserveCombatPatrol(id, fleet, encounter, round, revision, "");
    }

    public boolean reserveCombatPatrol(String id, CampaignFleetAPI fleet, String encounter, String round,
                                       long revision, String witnessedRound) {
        if (!(mirrors.get(id) instanceof CoopFleetMirror mirror) || mirror.mirrorFleetOrNull() != fleet || fleet == null
                || encounter.isBlank() || round.isBlank() || revision < 1) return false;
        var requested = new CombatPatrol(id, fleet, encounter, round, revision);
        if (fleet.getBattle() != null && (combatPatrol == null || witnessedRound.isEmpty()
                || !id.equals(combatPatrol.id()) || !witnessedRound.equals(combatPatrol.round())
                || witnessedRound.equals(round))) return false;
        if (combatPatrol != null) {
            if (combatPatrol.equals(requested)) return !releasingCombatPatrol;
            if (combatPatrol.fleet() != fleet || !combatPatrol.encounter().equals(encounter)
                    || revision != combatPatrol.revision() + 1 || combatPatrol.round().equals(round)) return false;
        }
        combatPatrol = requested;
        releasingCombatPatrol = false;
        pendingReconcile.remove(id);
        if (id.equals(dialogMirrorId)) dialogDeferredSnapshot = null;
        return true;
    }

    public void releaseCombatPatrol(String round) {
        if (combatPatrol != null && combatPatrol.round().equals(round)) {
            releasingCombatPatrol = true;
            finishCombatPatrolRelease();
        }
    }

    private void finishCombatPatrolRelease() {
        if (!releasingCombatPatrol || combatPatrol == null || combatPatrol.fleet().getBattle() != null) return;
        String id = combatPatrol.id();
        if (mirrors.get(id) instanceof CoopFleetMirror mirror && mirror.mirrorFleetOrNull() == combatPatrol.fleet())
            mirror.invalidateRoster();
        pendingReconcile.remove(id);
        lastAppliedHash.remove(id);
        combatPatrol = null;
        releasingCombatPatrol = false;
    }

    private boolean reservedPatrol(String id) { return combatPatrol != null && combatPatrol.id().equals(id); }
    /** The {@code fleetHash} of the last snapshot actually applied per fleet (freeze release test). */
    private final Map<String, String> lastAppliedHash = new HashMap<>();
    private final Map<String, PendingReconcile> pendingReconcile = new LinkedHashMap<>();
    /** The mirror the local player's open dialog is interacting with, or null. One at a time. */
    private String dialogMirrorId;
    private long dialogHoldStartedAtMillis;
    private CoopNpcFleetSnapshot dialogDeferredSnapshot;
    private double dialogDeferredSampleTimeSeconds;
    /** Guards the "rebuild held" line so a 1 Hz set cadence cannot flood the log through a dialog. */
    private String dialogHeldLoggedHash;
    private Set<String> distressResponders = Set.of();
    private Set<String> nearbyDistressFleets = Set.of();

    public CoopFleetMirrorRegistry() {
        this(CoopFleetMirror::new);
    }

    public CoopFleetMirrorRegistry(Supplier<? extends CoopNpcMirror> mirrorFactory) {
        this(mirrorFactory, System::currentTimeMillis);
    }

    public CoopFleetMirrorRegistry(Supplier<? extends CoopNpcMirror> mirrorFactory,
                                   LongSupplier clockMillis) {
        this.mirrorFactory = Objects.requireNonNull(mirrorFactory, "mirrorFactory");
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
    }

    /** Finds the native object already driven for this host fleet on the current machine. */
    public CampaignFleetAPI trackedNpcFleet(String hostId) {
        var retained = diktatRecipient(hostId);
        if (retained != null) return retained;
        return mirrors.get(hostId) instanceof CoopFleetMirror mirror ? mirror.mirrorFleetOrNull() : null;
    }

    /** Apply the optional per-caller help offers after the corresponding fleet set. */
    public void applyDistressAid(Map<?, ?> offers, String localPlayer) {
        if (offers.isEmpty() && distressResponders.isEmpty()) return;
        var current = new HashSet<String>();
        for (var offer : offers.entrySet()) {
            if (!(offer.getKey() instanceof String id) || !(offer.getValue() instanceof String caller)) continue;
            coop.campaign.CoopDistressAid.mirror(trackedNpcFleet(id), id, caller, localPlayer);
            current.add(id);
        }
        for (String id : distressResponders) {
            if (!current.contains(id)) coop.campaign.CoopDistressAid.mirror(trackedNpcFleet(id), id, null, localPlayer);
        }
        distressResponders = current;
    }

    public void applyNearbyDistress(Map<?, ?> offers) {
        if (offers.isEmpty() && nearbyDistressFleets.isEmpty()) return;
        var current = new HashSet<String>();
        for (var offer : offers.entrySet()) {
            if (!(offer.getKey() instanceof String id) || !(offer.getValue() instanceof String state)) continue;
            coop.career.CoopNearbyDistress.project(trackedNpcFleet(id), id, state);
            current.add(id);
        }
        for (String id : nearbyDistressFleets) {
            if (!current.contains(id)) coop.career.CoopNearbyDistress.project(trackedNpcFleet(id), id, null);
        }
        nearbyDistressFleets = current;
    }

    /** Adopts an exact, fully tracked Lion's Guard replica without creating or changing any member. */
    public boolean retainDiktatRecipient(String hostId, CampaignFleetAPI expected) {
        var sector = currentDiktatSector();
        if (sector == null || !usableDiktatFleet(hostId, expected)) return false;
        var saved = diktatRecipients(sector, false);
        if (saved.containsKey(hostId)) return diktatRecipient(hostId) == expected;
        if (expected.getContainingLocation() == null || pendingReconcile.containsKey(hostId)
                || hostId.equals(dialogMirrorId) || !(mirrors.get(hostId) instanceof CoopFleetMirror mirror)) return false;
        var identities = mirror.trackedDiktatRoster(hostId, expected);
        if (identities == null || identities.size() > MAX_DIKTAT_ROSTER || campaign(sector) == null) return false;
        var index = diktatRecipients(sector, true);
        if (index == null || index.containsKey(hostId)) return false;
        stampDiktatRecipient(sector, expected, identities);
        index.put(hostId, expected);
        authorizedDiktatRecipients.put(hostId, expected);
        forgetOrdinaryMirror(hostId);
        return true;
    }

    /** Rebinds the saved original after the caller authenticates the new campaign lease. */
    public boolean rebindDiktatRecipient(String hostId, CampaignFleetAPI saved) {
        return rebindDiktatRecipient(hostId, saved, null);
    }

    /** A saved interrupted attachment may already contain the exact escrow member. */
    public boolean rebindDiktatRecipient(String hostId, CampaignFleetAPI saved, FleetMemberAPI alreadyAttached) {
        var sector = currentDiktatSector();
        if (sector == null || !usableDiktatFleet(hostId, saved) || diktatRecipients(sector, false).get(hostId) != saved)
            return false;
        var identities = diktatIdentities(sector, saved);
        if (identities == null || mirrors.containsKey(hostId)) return false;
        if (!CoopFleetMirror.matchesDiktatRoster(saved, identities)) {
            if (alreadyAttached == null || !registerDiktatMember(saved, identities, alreadyAttached, alreadyAttached.getId())) return false;
            stampDiktatRecipient(sector, saved, identities);
        }
        authorizedDiktatRecipients.put(hostId, saved);
        return true;
    }

    public CampaignFleetAPI diktatRecipient(String hostId) {
        var sector = currentDiktatSector();
        var fleet = authorizedDiktatRecipients.get(hostId);
        return sector != null && fleet != null && diktatRecipients(sector, false).get(hostId) == fleet ? fleet : null;
    }

    public boolean ownsSavedDiktatBattleRecipient(String hostId, CampaignFleetAPI expected) {
        return isSavedDiktatRecipient(currentDiktatSector(), hostId, expected);
    }

    /** The campaign keeps this original fleet across loads, before the room renews its lease. */
    static boolean isSavedDiktatRecipient(SectorAPI sector, String hostId, CampaignFleetAPI expected) {
        return sector != null && hostId != null && !hostId.isBlank() && expected != null
                && diktatRecipients(sector, false).get(hostId) == expected
                && diktatIdentities(sector, expected) != null;
    }

    public String savedDiktatBattleMemberId(String hostId, CampaignFleetAPI expected, FleetMemberAPI member) {
        if (member == null || !ownsSavedDiktatBattleRecipient(hostId, expected)
                || member.getFleetData() != expected.getFleetData()) return "";
        var identities = diktatIdentities(diktatSector, expected);
        return identities == null ? "" : identities.getOrDefault(member.getId(), "");
    }

    public boolean recordDiktatBattleSurvivors(String hostId, CampaignFleetAPI expected, Set<String> survivors) {
        if (!ownsSavedDiktatBattleRecipient(hostId,expected)) return false;
        var sector = currentDiktatSector();
        var original = diktatIdentities(sector,expected);
        if (original == null || survivors.isEmpty()) return false;
        var retained = new LinkedHashMap<String,String>();
        for (var member : CoopFleetMirror.nativeDiktatMembers(expected.getFleetData())) {
            String id = original.get(member.getId());
            if (id == null || !survivors.contains(id)) return false;
            retained.put(member.getId(),id);
        }
        if (retained.size() != survivors.size()) return false;
        stampDiktatRecipient(sector,expected,retained);
        authorizedDiktatRecipients.put(hostId,expected);
        return true;
    }

    /** Adds the host's stable member identity after the owner has attached that same native member. */
    public boolean recordDiktatRecipientMember(String hostId, CampaignFleetAPI expected, FleetMemberAPI member,
                                                String hostMemberId) {
        var sector = currentDiktatSector();
        if (sector == null || !usableDiktatFleet(hostId, expected) || diktatRecipient(hostId) != expected) return false;
        var identities = diktatIdentities(sector, expected);
        if (identities == null || !registerDiktatMember(expected, identities, member, hostMemberId)) return false;
        stampDiktatRecipient(sector, expected, identities);
        return true;
    }

    private static boolean registerDiktatMember(CampaignFleetAPI expected, Map<String, String> identities,
                                               FleetMemberAPI member, String hostMemberId) {
        if (member == null || hostMemberId == null || hostMemberId.isBlank() || !hostMemberId.equals(member.getId())
                || member.getFleetData() != expected.getFleetData() || member.getHullSpec() == null
                || !"ziggurat".equals(member.getHullSpec().getBaseHullId())) return false;
        if (CoopFleetMirror.nativeDiktatMembers(expected.getFleetData()).stream()
                .noneMatch(candidate -> candidate == member)) return false;
        String before = identities.get(member.getId());
        if (before != null) return hostMemberId.equals(before) && CoopFleetMirror.matchesDiktatRoster(expected, identities);
        if (identities.size() >= MAX_DIKTAT_ROSTER || identities.containsValue(hostMemberId)) return false;
        identities.put(member.getId(), hostMemberId);
        return CoopFleetMirror.matchesDiktatRoster(expected, identities);
    }

    /** Keeps a retired native recipient from reappearing through an older ordinary NPC set. */
    public boolean finishDiktatRecipient(String hostId, CampaignFleetAPI exact) {
        var sector = currentDiktatSector();
        if (sector == null || exact == null || diktatRecipients(sector, false).get(hostId) != exact
                || diktatIdentities(sector, exact) == null
                || exact.isAlive() && !exact.isDespawning()) return false;
        diktatRecipients(sector, true).put(hostId, DIKTAT_TERMINAL);
        authorizedDiktatRecipients.remove(hostId);
        return true;
    }

    private SectorAPI currentDiktatSector() {
        var sector = Global.getSector();
        if (diktatSector != sector) {
            authorizedDiktatRecipients.clear();
            diktatSector = sector;
        }
        return sector;
    }

    private static boolean usableDiktatFleet(String hostId, CampaignFleetAPI fleet) {
        if (hostId == null || hostId.isBlank() || fleet == null || !fleet.isAlive() || fleet.isDespawning()
                || fleet.getBattle() != null || fleet.isInHyperspaceTransition() || fleet.getFleetData() == null
                || fleet.getFaction() == null || !Factions.DIKTAT.equals(fleet.getFaction().getId())) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        return memory != null && hostId.equals(memory.get(CoopMirrorTags.NPC_MIRROR_TAG));
    }

    private static String campaign(SectorAPI sector) {
        var save = sector == null ? null : sector.getPersistentData();
        return save != null && save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String id && !id.isBlank() ? id : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> diktatRecipients(SectorAPI sector, boolean create) {
        if (campaign(sector) == null) return Map.of();
        var save = sector.getPersistentData();
        Object existing = create ? save.computeIfAbsent(DIKTAT_RECIPIENTS, key -> new LinkedHashMap<String, Object>())
                : save.get(DIKTAT_RECIPIENTS);
        return existing instanceof Map<?, ?> entries ? (Map<String, Object>) entries : create ? null : Map.of();
    }

    private static Map<String, String> diktatIdentities(SectorAPI sector, CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(DIKTAT_MARKER) instanceof List<?> row) || row.size() != 2
                || !Objects.equals(campaign(sector), row.get(0)) || !(row.get(1) instanceof Map<?, ?> ids)
                || ids.isEmpty() || ids.size() > MAX_DIKTAT_ROSTER) return null;
        var result = new LinkedHashMap<String, String>();
        var hosts = new HashSet<String>();
        for (var entry : ids.entrySet()) {
            if (!(entry.getKey() instanceof String local) || local.isBlank() || !(entry.getValue() instanceof String host)
                    || host.isBlank() || !hosts.add(host)) return null;
            result.put(local, host);
        }
        return result;
    }

    private static void stampDiktatRecipient(SectorAPI sector, CampaignFleetAPI fleet, Map<String, String> identities) {
        // Keep the exact NPC identity tag. The guest suppressor exempts tagged fleets from sweeps.
        fleet.getMemoryWithoutUpdate().set(DIKTAT_MARKER,
                new ArrayList<>(List.of(campaign(sector), new LinkedHashMap<>(identities))));
    }

    private void forgetOrdinaryMirror(String id) {
        mirrors.remove(id);
        pendingReconcile.remove(id);
        lastAppliedHash.remove(id);
    }

    /**
     * Reconciles the local mirror set against the host's authoritative set. Idempotent.
     * {@code sampleTimeSeconds} (Phase 29 M1) stamps each entry's position/velocity into its mirror's
     * interpolation buffer — the set rides TCP, so the stamp comes from the message payload rather
     * than a datagram section.
     */
    public void applySet(CoopNpcFleetSetSnapshot set, double sampleTimeSeconds) {
        applySet(set, sampleTimeSeconds, clockMillis.getAsLong());
    }

    /** Clock-injected form (see {@link #applySet(CoopNpcFleetSetSnapshot, double)}); tests drive this one. */
    public void applySet(CoopNpcFleetSetSnapshot set, double sampleTimeSeconds, long nowMillis) {
        Objects.requireNonNull(set, "set");

        finishCombatPatrolRelease();
        Set<String> incoming = new java.util.HashSet<>();
        for (CoopNpcFleetSnapshot snapshot : set.fleets()) {
            incoming.add(snapshot.coopFleetId());
            applySnapshot(snapshot, sampleTimeSeconds, nowMillis);
        }

        // Dispose mirrors the host no longer reports.
        List<String> removed = new ArrayList<>();
        for (String id : mirrors.keySet()) {
            if (!incoming.contains(id) && !reservedPatrol(id)) {
                removed.add(id);
            }
        }
        for (String id : removed) {
            CoopNpcMirror mirror = mirrors.remove(id);
            pendingReconcile.remove(id);
            lastAppliedHash.remove(id);
            if (id.equals(dialogMirrorId)) {
                // The host says the fleet is gone: there is nothing left to hold a rebuild for, and
                // keeping the id would let a later mirror reusing it inherit the hold.
                dialogMirrorId = null;
                dialogHoldStartedAtMillis = 0L;
                dialogDeferredSnapshot = null;
                dialogDeferredSampleTimeSeconds = 0.0;
                dialogHeldLoggedHash = null;
            }
            if (mirror != null) {
                mirror.dispose();
            }
        }
        pendingReconcile.keySet().retainAll(mirrors.keySet());
    }

    /** Update only the invited targets. Omission from this subset has no removal semantics. */
    public void upsertForBattle(CoopNpcFleetSetSnapshot targets, double sampleTimeSeconds) {
        long now = clockMillis.getAsLong();
        for (CoopNpcFleetSnapshot snapshot : targets.fleets()) {
            applySnapshot(snapshot, sampleTimeSeconds, now);
        }
    }

    private void applySnapshot(CoopNpcFleetSnapshot snapshot, double sampleTimeSeconds, long nowMillis) {
        String id = snapshot.coopFleetId();
        if (reservedPatrol(id) || diktatRecipients(currentDiktatSector(), false).containsKey(id)) return;
        PendingReconcile pending = pendingReconcile.get(id);
        if (pending != null) {
            if (shouldDeferReassert(pending.markHash(), pending.markedAtMillis(),
                    snapshot.fleetHash(), nowMillis)) {
                // Frozen: the local battle changed this fleet and the host has not caught up yet.
                // Keep the snapshot (replacing any older deferred one) so the timeout has
                // something to apply if the host never sends another set.
                pendingReconcile.put(id, new PendingReconcile(pending.markHash(),
                        pending.markedAtMillis(), snapshot, sampleTimeSeconds));
                return;
            }
            pendingReconcile.remove(id);
            CoopLog.debug(CoopFleetMirrorRegistry.class, "Coop mirror released from post-battle"
                    + " freeze coopFleetId=" + id + " fleetHash=" + snapshot.fleetHash());
        }
        if (shouldHoldForDialog(dialogMirrorId, dialogHoldStartedAtMillis, id,
                lastAppliedHash.get(id), snapshot.fleetHash(), nowMillis)) {
            // The player is standing in an encounter dialog on this exact mirror and the host
            // just changed its roster. Rebuilding now empties every member's crew composition
            // under the open dialog and the paused world never syncs it back, so the dialog reads
            // 0% CR for every ship. Keep the newest snapshot and apply it on close.
            dialogDeferredSnapshot = snapshot;
            dialogDeferredSampleTimeSeconds = sampleTimeSeconds;
            if (!Objects.equals(dialogHeldLoggedHash, snapshot.fleetHash())) {
                dialogHeldLoggedHash = snapshot.fleetHash();
                CoopLog.info(CoopFleetMirrorRegistry.class, "Coop mirror roster rebuild held"
                        + " while the player's dialog is open coopFleetId=" + id
                        + " fleetHash=" + snapshot.fleetHash());
            }
            return;
        }
        CoopNpcMirror mirror = mirrors.get(id);
        if (mirror == null) {
            mirror = Objects.requireNonNull(mirrorFactory.get(), "mirrorFactory.get()");
            mirrors.put(id, mirror);
        }
        mirror.applySnapshot(snapshot, sampleTimeSeconds);
        lastAppliedHash.put(id, snapshot.fleetHash());
    }

    /**
     * Freezes a mirror the local battle just changed until the host's set reflects the outcome. See
     * the class doc for the release conditions. Re-marking an already-marked fleet only refreshes the
     * clock — the hash recorded at the first mark is the one the release test compares against, and
     * any snapshot already deferred by {@link #applySet} is carried over so the timeout still has the
     * host's latest word to apply.
     */
    public void markPendingReconcile(String coopFleetId, long nowMillis) {
        if (coopFleetId == null || coopFleetId.isEmpty() || reservedPatrol(coopFleetId) || !mirrors.containsKey(coopFleetId)) {
            return;
        }
        PendingReconcile existing = pendingReconcile.get(coopFleetId);
        String markHash = existing != null ? existing.markHash() : lastAppliedHash.get(coopFleetId);
        CoopNpcFleetSnapshot deferred = existing != null ? existing.deferredSnapshot() : null;
        double deferredSample = existing != null ? existing.deferredSampleTimeSeconds() : 0.0;
        pendingReconcile.put(coopFleetId, new PendingReconcile(markHash == null ? "" : markHash,
                nowMillis, deferred, deferredSample));
        if (existing == null) {
            // Only the first mark is worth a line: the freeze is refreshed on the battle's status
            // cadence so a long fight cannot outlive its wall-clock timeout.
            CoopLog.info(CoopFleetMirrorRegistry.class, "Coop mirror frozen pending host battle"
                    + " reconciliation coopFleetId=" + coopFleetId);
        }
    }

    /**
     * The freeze predicate, pure so it can be unit-tested: keep skipping this fleet's snapshots while
     * the mark is inside its timeout <em>and</em> the host is still reporting the same roster it had
     * before the battle.
     */
    static boolean shouldDeferReassert(String markHash, long markedAtMillis, String incomingHash,
                                       long nowMillis) {
        if (nowMillis - markedAtMillis >= PENDING_RECONCILE_TIMEOUT_MILLIS) {
            return false;
        }
        return Objects.equals(markHash == null ? "" : markHash,
                incomingHash == null ? "" : incomingHash);
    }

    // ---- 2026-09-13: the open-encounter-dialog structural hold ------------------------------------

    /**
     * Tells the registry which mirror (if any) the local player's open interaction dialog is talking
     * to. Driven once per frame by the guest pump, beside the shield pass, from the same "read the
     * sector here so the mirrors stay engine-dumb" rule — the registry never looks at {@code Global}.
     *
     * <p>Note this is deliberately <em>not</em> the value the shield pass gets. That one is null while
     * a dialog owns the screen (by then vanilla drives the encounter and the shield can go back up);
     * this one is the target <em>only</em> while a dialog owns the screen, which is exactly the window
     * a roster rebuild must not land in.
     *
     * <p>Also the hold's expiry tick: a dialog nobody ever closes releases after
     * {@link #DIALOG_HOLD_CAP_MILLIS} anyway.
     *
     * @param dialogInteractionTarget the fleet the open dialog is interacting with, or null when no
     *                                dialog owns the screen
     * @param nowMillis the pump's wall clock for this frame
     */
    public void noteDialogInteraction(Object dialogInteractionTarget, long nowMillis) {
        String targetId = resolveMirrorId(dialogInteractionTarget);
        if (targetId != null && targetId.equals(dialogMirrorId)) {
            if (nowMillis - dialogHoldStartedAtMillis >= DIALOG_HOLD_CAP_MILLIS) {
                releaseDialogHold("cap");
            }
            return;
        }
        if (dialogMirrorId != null) {
            releaseDialogHold("closed");
        }
        if (targetId != null) {
            dialogMirrorId = targetId;
            dialogHoldStartedAtMillis = nowMillis;
        }
    }

    /** The mirror currently shielded from structural rebuilds by an open dialog (tests/diagnostics). */
    public String dialogHeldFleetId() {
        return dialogMirrorId;
    }

    /**
     * The hold predicate, pure like {@link #shouldDeferReassert} beside it: hold only the one mirror
     * the dialog is on, only a snapshot that would actually rebuild the roster (a differing {@code
     * fleetHash}), only while the cap has not run out — and never a mirror that has no roster yet
     * ({@code lastAppliedHash == null}), because holding that one leaves the dialog looking at an
     * empty fleet, which is strictly worse than the rebuild.
     */
    static boolean shouldHoldForDialog(String dialogMirrorId, long dialogHoldStartedAtMillis,
                                       String fleetId, String lastAppliedHash, String incomingHash,
                                       long nowMillis) {
        if (dialogMirrorId == null || !dialogMirrorId.equals(fleetId) || lastAppliedHash == null) {
            return false;
        }
        if (nowMillis - dialogHoldStartedAtMillis >= DIALOG_HOLD_CAP_MILLIS) {
            return false;
        }
        return !Objects.equals(lastAppliedHash, incomingHash == null ? "" : incomingHash);
    }

    /** Drops the hold and applies whatever it was sitting on. {@code reason} only reaches the log. */
    private void releaseDialogHold(String reason) {
        String id = dialogMirrorId;
        CoopNpcFleetSnapshot deferred = dialogDeferredSnapshot;
        double sample = dialogDeferredSampleTimeSeconds;
        dialogMirrorId = null;
        dialogHoldStartedAtMillis = 0L;
        dialogDeferredSnapshot = null;
        dialogDeferredSampleTimeSeconds = 0.0;
        dialogHeldLoggedHash = null;
        if (deferred == null || id == null || reservedPatrol(id)) {
            return;
        }
        CoopNpcMirror mirror = mirrors.get(id);
        if (mirror == null) {
            return;
        }
        // The post-battle freeze outranks this one whenever both are standing (the player is in the
        // salvage screen of a mirror they just destroyed). That freeze exists to stop a resurrection,
        // and this snapshot predates the battle, so it is handed over rather than applied: the
        // freeze's own release conditions then decide its fate, exactly as if applySet had skipped it.
        PendingReconcile pending = pendingReconcile.get(id);
        if (pending != null) {
            pendingReconcile.put(id, new PendingReconcile(pending.markHash(),
                    pending.markedAtMillis(), deferred, sample));
            CoopLog.info(CoopFleetMirrorRegistry.class, "Coop mirror roster rebuild released ("
                    + reason + ") into the post-battle freeze coopFleetId=" + id);
            return;
        }
        mirror.applySnapshot(deferred, sample);
        lastAppliedHash.put(id, deferred.fleetHash());
        CoopLog.info(CoopFleetMirrorRegistry.class, "Coop mirror roster rebuild released ("
                + reason + ") coopFleetId=" + id + " fleetHash=" + deferred.fleetHash());
    }

    public String hostMemberId(String target, Object engineFleet, String engineMemberId) {
        var retained = diktatRecipient(target);
        if (retained != null && retained == engineFleet) {
            var identities = diktatIdentities(diktatSector, retained);
            return identities == null ? "" : identities.getOrDefault(engineMemberId, "");
        }
        CoopNpcMirror mirror = mirrors.get(target);
        if (mirror == null || !mirror.isMirrorFleet(engineFleet)) return "";
        if (engineFleet instanceof CampaignFleetAPI fleet && fleet.getMemoryWithoutUpdate() != null
                && fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.DIKTAT_PROJECTED_MEMBER) instanceof FleetMemberAPI projected
                && engineMemberId != null && engineMemberId.equals(projected.getId())) return engineMemberId;
        return mirror.hostMemberId(engineMemberId);
    }

    /** Which mirror owns this engine fleet, or null. Identity-based; see {@link CoopNpcMirror#isMirrorFleet}. */
    private String resolveMirrorId(Object fleet) {
        if (fleet == null) {
            return null;
        }
        for (Map.Entry<String, CoopNpcMirror> entry : mirrors.entrySet()) {
            if (entry.getValue().isMirrorFleet(fleet)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * Expires timed-out post-battle freezes on a wall clock instead of on set arrival. Driven once
     * per frame by the guest pump.
     *
     * <p>{@link #shouldDeferReassert} is only consulted from {@link #applySet}, so before this
     * existed the timeout could only fire when the host sent another {@code NPC_FLEET_SET} — and the
     * host sends one only when its structural hash changes. A freeze whose {@code BATTLE_RESULT} was
     * lost, against a host set that then sat unchanged, stayed frozen forever, which is exactly the
     * permanent divergence the class doc promises cannot happen.
     *
     * <p>For every mark at or past {@link #PENDING_RECONCILE_TIMEOUT_MILLIS} the mark is dropped. If
     * {@link #applySet} deferred a snapshot while the freeze stood, and the mirror is still
     * registered, that snapshot is applied now with the {@code sampleTimeSeconds} it arrived with.
     * Re-using the original (old) sample time is deliberate: {@link CoopFleetMirror#applySnapshot}
     * runs its {@code isStaleSample} check against the newest motion sample and skips only the
     * position stamp when the sample is older, while transponder state, sensors, roster and action
     * text still apply. Stamping a stale position into the interpolation buffer would yank the mirror
     * backwards; skipping the roster would leave the divergence in place.
     *
     * @param nowMillis the pump's wall clock for this frame
     */
    public void expirePendingReconcile(long nowMillis) {
        finishCombatPatrolRelease();
        if (pendingReconcile.isEmpty()) {
            return;
        }
        List<String> expired = new ArrayList<>();
        for (Map.Entry<String, PendingReconcile> entry : pendingReconcile.entrySet()) {
            if (nowMillis - entry.getValue().markedAtMillis() >= PENDING_RECONCILE_TIMEOUT_MILLIS) {
                expired.add(entry.getKey());
            }
        }
        for (String id : expired) {
            PendingReconcile pending = pendingReconcile.remove(id);
            CoopNpcFleetSnapshot deferred = pending == null ? null : pending.deferredSnapshot();
            CoopNpcMirror mirror = mirrors.get(id);
            if (deferred != null && mirror != null) {
                mirror.applySnapshot(deferred, pending.deferredSampleTimeSeconds());
                lastAppliedHash.put(id, deferred.fleetHash());
                CoopLog.info(CoopFleetMirrorRegistry.class, "Coop mirror post-battle freeze timed"
                        + " out, applying the host's last snapshot coopFleetId=" + id
                        + " fleetHash=" + deferred.fleetHash());
            } else {
                CoopLog.info(CoopFleetMirrorRegistry.class, "Coop mirror post-battle freeze timed"
                        + " out with no deferred snapshot; the next set applies normally"
                        + " coopFleetId=" + id);
            }
        }
    }

    /** Fleets currently frozen pending the host's battle reconciliation (diagnostics + tests). */
    public Set<String> pendingReconcileIds() {
        return new java.util.LinkedHashSet<>(pendingReconcile.keySet());
    }

    /** Routes motion records to existing mirrors; records for unknown fleets are ignored (the next
     * set creates them). {@code sampleTimeSeconds} is the datagram section's stream-time stamp. */
    public void applyMotion(List<CoopNpcFleetMotion> motions, double sampleTimeSeconds) {
        if (motions == null || motions.isEmpty()) {
            return;
        }
        for (CoopNpcFleetMotion motion : motions) {
            if (reservedPatrol(motion.coopFleetId())) continue;
            CoopNpcMirror mirror = mirrors.get(motion.coopFleetId());
            if (mirror != null) {
                // Deliberately not gated on the post-battle freeze: motion carries no roster, and a
                // surviving mirror must keep moving while its roster waits for the host.
                mirror.applyMotion(motion, sampleTimeSeconds);
            }
        }
    }

    /**
     * Phase 29 M1, once per frame from the pump: every mirror renders its buffered trajectory at the
     * shared cursor. Runs (harmlessly) while paused — the cursor simply has not moved.
     */
    public void advanceMotion(double cursorSeconds) {
        advanceMotion(cursorSeconds, Double.NaN);
    }

    public void advanceMotion(double cursorSeconds, double gameDtSeconds) {
        if (Double.isNaN(cursorSeconds)) {
            return;
        }
        for (CoopNpcMirror mirror : mirrors.values()) {
            if (combatPatrol == null || mirror != mirrors.get(combatPatrol.id())) mirror.advanceMotion(cursorSeconds, gameDtSeconds);
        }
    }

    /**
     * Re-asserts every mirror's engagement shield. Driven once per frame by the pump: the shield is a
     * ~1 s fader that nothing else refreshes, so skipping a frame would leave the mirrors engageable.
     *
     * <p>The one exception is the mirror the local player has targeted for interaction, whose shield
     * is cleared instead so the engine's player-combat-initiation block will actually open the
     * encounter. The decision is threaded in from the pump — the mirrors never read the sector.
     *
     * <p>Phase 14b folds the per-frame sensor re-assert into the same pass, for the same reason and at
     * the same cost profile: {@link CoopNpcMirror#assertSensorState()}.
     *
     * @param playerInteractionTarget the local player fleet's interaction target, or null for none
     */
    public void assertEngagementShields(Object playerInteractionTarget) {
        assertEngagementShields(playerInteractionTarget, clockMillis.getAsLong());
    }

    /**
     * Clock-injected form; the pump drives this one so the whole frame shares one clock read, and
     * tests drive it to pin the mirrors' re-assert cadence.
     *
     * @param nowMillis the pump's wall clock (see {@link CoopNpcMirror#assertEngagementShield})
     */
    public void assertEngagementShields(Object playerInteractionTarget, long nowMillis) {
        for (CoopNpcMirror mirror : mirrors.values()) {
            mirror.assertEngagementShield(playerInteractionTarget, nowMillis);
            mirror.assertSensorState();
        }
    }

    /** Disposes every mirror and clears the registry (session end / teardown). */
    public void disposeAll() {
        distressResponders = Set.of();
        nearbyDistressFleets = Set.of();
        for (CoopNpcMirror mirror : mirrors.values()) {
            mirror.dispose();
        }
        mirrors.clear();
        combatPatrol = null;
        releasingCombatPatrol = false;
        authorizedDiktatRecipients.clear();
        pendingReconcile.clear();
        lastAppliedHash.clear();
        dialogMirrorId = null;
        dialogHoldStartedAtMillis = 0L;
        dialogDeferredSnapshot = null;
        dialogDeferredSampleTimeSeconds = 0.0;
        dialogHeldLoggedHash = null;
    }

    public int size() {
        return mirrors.size();
    }

    /** Current host-id membership without copying the registry's id set. */
    public boolean containsFleetId(String id) {
        return mirrors.containsKey(id);
    }

    /** The currently mirrored host fleet ids (used by the CoopDebug NPC-set dump). */
    public Set<String> fleetIds() {
        return new java.util.LinkedHashSet<>(mirrors.keySet());
    }

    /**
     * Cheap change detector for the mirrored id set: a rolling hash over the ids in registry order.
     * The CoopDebug NPC-set dump ran {@link #fleetIds()} (a fresh 43-entry LinkedHashSet) plus a string
     * concat every frame just to find out nothing had changed, which perturbed the very measurement
     * runs it was on for (perf audit #16). Order-sensitive on purpose — insertion order changing is
     * itself a change worth printing — and free, because {@code String.hashCode} is cached.
     */
    public int fleetIdsHash() {
        int hash = 1;
        for (String id : mirrors.keySet()) {
            hash = 31 * hash + (id == null ? 0 : id.hashCode());
        }
        return hash;
    }

    /**
     * A standing freeze. {@code deferredSnapshot} is the most recent snapshot {@link #applySet}
     * skipped for this fleet (null until one arrives), kept so {@link #expirePendingReconcile} can
     * apply the host's last word rather than waiting for a set that may never come.
     */
    private record PendingReconcile(String markHash, long markedAtMillis,
                                    CoopNpcFleetSnapshot deferredSnapshot,
                                    double deferredSampleTimeSeconds) {
    }
}
