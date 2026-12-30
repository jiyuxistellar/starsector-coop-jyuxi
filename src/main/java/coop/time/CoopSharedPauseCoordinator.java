package coop.time;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Phase 11: shared pause coordinator. A small, foundational extension of the Phase 7 time lock that
 * lets either player assert a <b>shared</b> pause so both clocks stop together and never desync.
 *
 * <p><b>Authority model.</b> The host is authoritative. It tracks the intents and computes the
 * effective pause as their OR:
 * <pre>effectivePaused = hostPauseIntent || hostScreenPauseIntent || anyGuestKeyPause || anyGuestScreenPause || eitherInCombat
 *                 || reconnectHold || encounterHandoffHold</pre>
 * The host applies {@code effectivePaused} to its own {@code Sector} clock; the value then rides the
 * existing Phase 7 {@code TIME_SNAPSHOT} to the guest, whose clock always follows the host snapshot.
 * The guest never calls {@code setPaused} locally to drive divergence — it only reports its
 * <i>intent</i> to the host via {@code PAUSE_INTENT} and waits for the host's snapshot.
 *
 * <p><b>Two guest intents, different override rules (v1 decision).</b> The guest has two distinct
 * pause sources and the host treats them differently:
 * <ul>
 *   <li><b>Key pause</b> ({@code guestKeyPauseIntent}) — the guest tapped the pause key. The host
 *   <i>may</i> override/resume past this (see {@link #onHostPauseKey()}), because it is a casual
 *   manual pause.</li>
 *   <li><b>Screen pause</b> ({@code guestScreenPauseIntent}) — the guest opened a vanilla-blocking
 *   screen (map/fleet/character/refit/cargo/intel/menu/dialog). The host <i>cannot</i> override this:
 *   it exists so the guest can read/plan without the host's world running on. It clears only when the
 *   guest closes the screen.</li>
 * </ul>
 *
 * <p><b>No guest-side sticky key bit (avoids desync).</b> Because the host may force-clear the key
 * pause, the guest does not keep its own copy of it: it sends the key intent on <i>every</i> press
 * (resolved against the observed pause state), so a host override can never leave the two out of
 * sync. The screen intent is a level the guest sends on open/close. The pause KEY is resolved against
 * {@link #observedPaused() observedPaused} so a tap always means "give me the opposite of what I see"
 * rather than a blind toggle — without it the guest could queue a phantom pause while the host already
 * holds the world paused, surfacing when the host later releases.
 *
 * <p>Phase 14 feeds combat-start/-end into {@link #setEitherInCombat(boolean)}; this phase does not
 * wire the combat trigger itself.
 *
 * <p>All methods are synchronized: the guest pause-key press arrives from the campaign input listener
 * while the rest is driven from the campaign pump; the two run on the campaign thread but may
 * interleave around input dispatch.
 */
public final class CoopSharedPauseCoordinator {
    /** Maximum hold if an ENGAGE_GUEST handoff never produces a guest screen or battle. */
    public static final long ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS = 30_000L;

    // ---- Host authority state (also the guest's view of its own reported intents) ----
    private static final String LEGACY_GUEST_ID = "legacy-guest";

    /** Independent pause intents and sequence watermark for each remote player. */
    private static final class GuestIntentState {
        private boolean keyPauseIntent;
        private boolean screenPauseIntent;
        private long appliedSeq = Long.MIN_VALUE;
    }

    private boolean hostPauseIntent;
    // UI auto-pause is transient and must never become a sticky manual host pause.
    private boolean hostScreenPauseIntent;
    public synchronized void setHostScreenPauseIntent(boolean paused) { boolean before=hostScreenPauseIntent;
        hostScreenPauseIntent = paused;
        if(before!=hostScreenPauseIntent)pauseTransition("HOST_SCREEN",before,hostScreenPauseIntent); }
    public synchronized boolean hostScreenPauseIntent() { return hostScreenPauseIntent; }
    private final Map<String, GuestIntentState> guestIntents = new LinkedHashMap<>();
    private boolean eitherInCombat;
    private java.util.Set<String> guestsInCombat=java.util.Set.of();
    /** Combat owns a separate UI: discard the preceding campaign screen/key level, not its sequence watermark. */
    public synchronized void setGuestsInCombat(java.util.Set<String> players) {
        for(String player:players)if(!guestsInCombat.contains(player)){
            GuestIntentState intent=guestIntents.get(normalizePlayerId(player));
            if(intent!=null&&coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","GUEST_RELEASE","WRITE","INFO","IN_COMBAT","","",player,"","held",intent.keyPauseIntent,"layer",intent.screenPauseIntent,"after",false);
            if(intent!=null){intent.screenPauseIntent=false;intent.keyPauseIntent=false;}
        }
        guestsInCombat=java.util.Set.copyOf(players);
    }
    private boolean reconnectHold;

    /** Temporary host-side clock hold between sending an encounter handoff and observing the guest UI. */
    private boolean encounterHandoffHold;
    private String encounterHandoffPlayer = "";
    private boolean encounterHandoffScreenObserved;
    private boolean encounterHandoffBattleObserved;
    private long encounterHandoffStartedAtMillis = Long.MIN_VALUE;

    public enum EncounterHandoffRelease {
        NONE,
        GUEST_SCREEN_OBSERVED,
        BATTLE_STARTED,
        RECONNECT_HOLD_TAKES_OVER,
        TIMEOUT
    }

    // ---- Guest local outgoing state ----
    private boolean guestScreenLevel;        // current local screen-open state (change-detected)
    private boolean pendingGuestKeyPress;    // a pause key press waiting to be forwarded
    private long localSeqCounter;

    // ---- Shared: the pause state this client currently observes on its own clock ----
    private boolean observedPaused;

    /* ===================== Host side ===================== */

    /**
     * Record the host's own pause intent. The pump uses this for vanilla <i>auto</i>-pause edges
     * (combat/messages, which reach the clock without the pause key); the pause key itself routes
     * through {@link #onHostPauseKey()}.
     */
    public synchronized void setHostPauseIntent(boolean paused) {
        boolean before=hostPauseIntent;
        hostPauseIntent = paused;
        if(before!=hostPauseIntent)pauseTransition("HOST_MANUAL",before,hostPauseIntent);
    }

    /**
     * Host pressed the pause key. Resolved against the observed pause state:
     * <ul>
     *   <li>running &rarr; assert the host pause;</li>
     *   <li>paused &rarr; resume: clear the host intent <i>and</i> force-clear the guest's manual
     *   (key) pause. The guest's screen pause is deliberately left alone, so the host can resume a
     *   guest's casual pause but cannot interrupt a guest reading a menu.</li>
     * </ul>
     */
    private void pauseTransition(String point,boolean before,boolean after){
        if(coop.presence.Flight.on())coop.presence.Flight.log("PAUSE",point,"WRITE","INFO",after?"ACQUIRED":"RELEASED","","","","",
                "scopeId",coop.presence.Flight.ref(this),"before",before,"after",after,"held",hostPauseIntent,"layer",hostScreenPauseIntent,
                "reconnect",reconnectHold,"entered",eitherInCombat,"controlHeld",encounterHandoffHold,
                "remaining","UNTIL_EVALUATED");
    }

    public synchronized void onHostPauseKey() {
        boolean before=hostPauseIntent;
        coop.presence.Flight.log("INPUT","HOST_PAUSE_ACTION","CALLBACK","INFO","BOUND_ACTION","","","","","observed",observedPaused,"manual",hostPauseIntent,"screen",hostScreenPauseIntent);
        if (observedPaused) {
            hostPauseIntent = false;
            clearGuestKeyIntents();
        } else {
            hostPauseIntent = true;
        }
        if(before!=hostPauseIntent)pauseTransition("HOST_MANUAL",before,hostPauseIntent);
    }

    public synchronized boolean hostPauseIntent() {
        return hostPauseIntent;
    }

    /**
     * Apply a guest manual (key) pause intent with last-writer-wins debounce: an intent whose
     * {@code seq} is not strictly greater than that sender's last applied seq is stale and ignored.
     * Returns true if applied.
     *
     * <p><b>Phase 20 M6 latency audit — why this cannot strand the host's clock.</b> The failure this
     * debounce would produce is "the guest unpaused, the host stayed paused" (or the reverse): an
     * intent overtaking its successor and the newer one then being discarded as stale. It is
     * unreachable on this transport. {@code PAUSE_INTENT} travels TCP over the single
     * {@code activeChannel}, JSON-line framed, and the pump drains that channel in arrival order —
     * so at 200 ms RTT with 2% loss the loss becomes a retransmit, i.e. <em>delay</em>, and delay
     * cannot reorder a byte stream. The guest stamps every intent from one monotonic
     * {@link #nextLocalSeq()} counter shared by both sources, so seqs from one sender arrive strictly
     * increasing and <em>every</em> intent is applied; the debounce never actually discards anything
     * in production.
     * It is kept as the guard for the one case that can go backwards — a resumed session whose peer is
     * a fresh process counting from zero, which {@link #resetGuestIntentWatermark(String)} handles —
     * and for any future carriage that is not a single ordered stream.
     *
     * <p>The two sources sharing one watermark is safe for the same reason: they also share the
     * sender's counter, so a SCREEN intent can never carry a seq that makes a later KEY intent look
     * stale.
     */
    public synchronized boolean applyGuestKeyPauseIntent(boolean paused, long seq) {
        return applyGuestKeyPauseIntent(LEGACY_GUEST_ID, paused, seq);
    }

    /**
     * Applies a key-pause intent for one sender. Each player has an independent sequence watermark,
     * so a newly joined or reconnected peer starting at a low sequence cannot be mistaken for stale
     * traffic from another player's stream.
     */
    public synchronized boolean applyGuestKeyPauseIntent(String playerId, boolean paused, long seq) {
        GuestIntentState intent = guestIntentFor(playerId);
        if (seq <= intent.appliedSeq) {
            return false;
        }
        intent.appliedSeq = seq;
        intent.keyPauseIntent = paused && !guestsInCombat.contains(normalizePlayerId(playerId));
        coop.presence.Flight.log("PAUSE","GUEST_MANUAL","WRITE","OK","COORDINATOR","","",playerId,"","scopeId",coop.presence.Flight.ref(intent),"seq",seq,"asked",paused,"after",intent.keyPauseIntent,"screen",intent.screenPauseIntent);
        return true;
    }

    /** Apply a guest screen-open pause intent with the same per-sender last-writer-wins debounce. */
    public synchronized boolean applyGuestScreenPauseIntent(boolean paused, long seq) {
        return applyGuestScreenPauseIntent(LEGACY_GUEST_ID, paused, seq);
    }

    public synchronized boolean applyGuestScreenPauseIntent(String playerId, boolean paused, long seq) {
        GuestIntentState intent = guestIntentFor(playerId);
        if (seq <= intent.appliedSeq) {
            return false;
        }
        intent.appliedSeq = seq;
        intent.screenPauseIntent = paused && !guestsInCombat.contains(normalizePlayerId(playerId));
        coop.presence.Flight.log("PAUSE","GUEST_SCREEN","WRITE","OK","COORDINATOR","","",playerId,"","scopeId",coop.presence.Flight.ref(intent),"seq",seq,"asked",paused,"after",intent.screenPauseIntent,"keyHeld",intent.keyPauseIntent);
        if (intent.screenPauseIntent && matchesEncounterHandoff(playerId)) {
            encounterHandoffScreenObserved = true;
        }
        return true;
    }

    /** True if any remote player currently asserts a manual pause. */
    public synchronized boolean guestKeyPauseIntent() {
        for (var entry : guestIntents.entrySet()) {
            GuestIntentState intent=entry.getValue();
            if (intent.keyPauseIntent && !guestsInCombat.contains(entry.getKey())) {
                return true;
            }
        }
        return false;
    }

    /** True if any remote player currently holds a screen-open pause. */
    public synchronized boolean guestScreenPauseIntent() {
        for (var entry : guestIntents.entrySet()) {
            GuestIntentState intent=entry.getValue();
            if (intent.screenPauseIntent && !guestsInCombat.contains(entry.getKey())) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean guestKeyPauseIntent(String playerId) {
        GuestIntentState intent = guestIntents.get(normalizePlayerId(playerId));
        return intent != null && intent.keyPauseIntent;
    }

    public synchronized boolean guestScreenPauseIntent(String playerId) {
        GuestIntentState intent = guestIntents.get(normalizePlayerId(playerId));
        return intent != null && intent.screenPauseIntent;
    }

    /**
     * Session resume: forget the last applied guest intent seq without touching any pause state.
     *
     * <p>Found by the Phase 20 M6 audit. The watermark is a property of the <em>sender's counter</em>,
     * and a guest that comes back as a fresh process (the supported rejoin: restart, load the
     * coordinated autosave, resume the same session id) starts that counter at zero again while the
     * host still holds whatever the old process reached. Every pause intent the returning guest sends
     * is then silently discarded as stale until it counts back past the old high-water mark — the host
     * ignoring the guest's pause key and screen opens for the first several presses, with nothing in
     * the log to say why.
     *
     * <p>Use the player-specific overload when a host accepts a returning guest. The no-argument
     * overload remains for legacy callers that truly reset the whole session. The intent values are
     * deliberately left alone — the world's pause state must survive the outage, only sequencing does
     * not.
     */
    public synchronized void resetGuestIntentWatermark() {
        for (GuestIntentState intent : guestIntents.values()) {
            intent.appliedSeq = Long.MIN_VALUE;
        }
    }

    /** Reset only the returning player's watermark; other players' in-flight ordering is untouched. */
    public synchronized void resetGuestIntentWatermark(String playerId) {
        GuestIntentState intent = guestIntents.get(normalizePlayerId(playerId));
        if (intent != null) {
            intent.appliedSeq = Long.MIN_VALUE;
        }
    }

    /** Host override: force-clear every guest's manual pause only; screen pauses remain authoritative. */
    public synchronized void forceClearGuestKeyPauseIntent() {
        clearGuestKeyIntents();
    }

    /** Clear one player's manual pause without affecting other players' intent. */
    public synchronized void forceClearGuestKeyPauseIntent(String playerId) {
        GuestIntentState intent = guestIntents.get(normalizePlayerId(playerId));
        if (intent != null) {
            if(intent.keyPauseIntent&&coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","GUEST_RELEASE","WRITE","INFO","MANUAL_CLEAR","","","","","scopeId",coop.presence.Flight.ref(intent),"layer",intent.screenPauseIntent,"after",false);
            intent.keyPauseIntent = false;
        }
    }

    /** Remove one peer's intent after its membership ends; unrelated peers keep their pause state. */
    public synchronized boolean removeGuestIntent(String playerId) {
        String player = normalizePlayerId(playerId);
        boolean releasedHold = player.equals(encounterHandoffPlayer);
        if (releasedHold) clearEncounterHandoffHold();
        GuestIntentState removed=guestIntents.remove(player);
        if(removed!=null)coop.presence.Flight.log("PAUSE","GUEST_RELEASE","WRITE","INFO","REMOVED","","",player,"","held",removed.keyPauseIntent,"layer",removed.screenPauseIntent,"after",false);
        return removed!=null || releasedHold;
    }

    private GuestIntentState guestIntentFor(String playerId) {
        return guestIntents.computeIfAbsent(normalizePlayerId(playerId), ignored -> new GuestIntentState());
    }

    private void clearGuestKeyIntents() {
        for (GuestIntentState intent : guestIntents.values()) {
            if(intent.keyPauseIntent&&coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","GUEST_RELEASE","WRITE","INFO","MANUAL_CLEAR","","","","","scopeId",coop.presence.Flight.ref(intent),"layer",intent.screenPauseIntent,"after",false);
            intent.keyPauseIntent = false;
        }
    }

    private static String normalizePlayerId(String playerId) {
        if (playerId == null || playerId.trim().isEmpty()) {
            throw new IllegalArgumentException("playerId must not be blank");
        }
        return playerId.trim();
    }

    /** Phase 14 hook: combat start/end. */
    public synchronized void setEitherInCombat(boolean inCombat) {
        boolean before=eitherInCombat;
        eitherInCombat = inCombat;
        if(before!=eitherInCombat)pauseTransition("COMBAT_HOLD",before,eitherInCombat);
    }

    public synchronized boolean eitherInCombat() {
        return eitherInCombat;
    }

    /**
     * Phase 20.2: the host holds the world for the whole reconnect grace window. Unlike every other
     * intent this one is not a player's choice — it is the session refusing to advance past a partner
     * who is not there to see it — so no pause key clears it and it outranks the rest in the HUD's
     * holder wording. Cleared when the window closes, whichever way it closes.
     */
    public synchronized void setReconnectHold(boolean held) {
        boolean before=reconnectHold;
        reconnectHold = held;
        if(before!=reconnectHold)pauseTransition("RECONNECT_HOLD",before,reconnectHold);
    }

    public synchronized boolean reconnectHold() {
        return reconnectHold;
    }

    /**
     * Starts a short host-side pause immediately when an ENGAGE_GUEST handoff is sent. This closes
     * the interval between the host sending the request and receiving the guest's blocking-screen
     * pause intent. The clock hold is transferred to that screen (or to the combat/reconnect intent)
     * once observed; it has a timeout so a lost handoff cannot freeze the campaign forever.
     */
    /**
     * Begins the temporary encounter hold while preserving a campaign pause already visible in the
     * engine but not represented by any coordinator intent. The existing effective state must be
     * sampled before installing the new hold, otherwise the hold masks the external pause.
     *
     * @return true when a pre-existing unrepresented pause was latched as host intent
     */
    public synchronized boolean beginEncounterHandoffHold(boolean campaignWasPaused, long nowMillis) {
        return beginEncounterHandoffHold("", campaignWasPaused, nowMillis);
    }

    public synchronized boolean beginEncounterHandoffHold(String player, boolean campaignWasPaused, long nowMillis) {
        boolean previouslyEffectivelyPaused = effectivePaused();
        armEncounterHandoffHold(player, nowMillis);
        boolean capturedExternalPause = campaignWasPaused && !previouslyEffectivelyPaused;
        if (capturedExternalPause) {
            hostPauseIntent = true;
            pauseTransition("EXTERNAL_CAPTURE",false,true);
        }
        return capturedExternalPause;
    }

    /** Low-level setter, primarily used for state transitions and focused tests. */
    public synchronized void setEncounterHandoffHold(boolean held, long nowMillis) {
        if (!held) {
            clearEncounterHandoffHold();
            return;
        }
        armEncounterHandoffHold("", nowMillis);
    }

    private void armEncounterHandoffHold(String player, long nowMillis) {
        if (!encounterHandoffHold) {
            encounterHandoffPlayer = player == null || player.isBlank() ? "" : normalizePlayerId(player);
            encounterHandoffStartedAtMillis = nowMillis;
            encounterHandoffScreenObserved = encounterHandoffPlayer.isEmpty()
                    ? guestScreenPauseIntent() : guestScreenPauseIntent(encounterHandoffPlayer);
        }
        encounterHandoffHold = true;
        coop.presence.Flight.log("PAUSE","ENCOUNTER_HELD","WRITE","INFO","ENCOUNTER","","",encounterHandoffPlayer,"","acquired",true,"screen",encounterHandoffScreenObserved);
    }

    private boolean matchesEncounterHandoff(String player) {
        return encounterHandoffHold && (encounterHandoffPlayer.isEmpty()
                || encounterHandoffPlayer.equals(normalizePlayerId(player)));
    }

    /** Keep an admitted battle edge even if the guest returns before the host's next clock tick. */
    public synchronized void noteGuestBattleStarted(String player) {
        if (matchesEncounterHandoff(player)) encounterHandoffBattleObserved = true;
    }

    public synchronized boolean encounterHandoffHold() {
        return encounterHandoffHold;
    }

    public synchronized void cancelEncounterHandoff(String player,long startedAt) {
        if (encounterHandoffHold && encounterHandoffStartedAtMillis == startedAt
                && encounterHandoffPlayer.equals(normalizePlayerId(player))) clearEncounterHandoffHold();
    }

    /**
     * Transfer or expire the handoff hold. Caller supplies the deadline so tests and the pump use
     * the same deterministic state transition. A screen-open edge is remembered even if open+close
     * arrive before this method runs, avoiding an unnecessary timeout after a declined encounter.
     */
    public synchronized EncounterHandoffRelease advanceEncounterHandoffHold(long nowMillis,
                                                                             long timeoutMillis) {
        if (!encounterHandoffHold) {
            return EncounterHandoffRelease.NONE;
        }
        if (encounterHandoffScreenObserved) {
            clearEncounterHandoffHold();
            return EncounterHandoffRelease.GUEST_SCREEN_OBSERVED;
        }
        if (eitherInCombat || encounterHandoffBattleObserved) {
            clearEncounterHandoffHold();
            return EncounterHandoffRelease.BATTLE_STARTED;
        }
        if (reconnectHold) {
            clearEncounterHandoffHold();
            return EncounterHandoffRelease.RECONNECT_HOLD_TAKES_OVER;
        }
        if (timeoutMillis >= 0L && nowMillis >= encounterHandoffStartedAtMillis
                && nowMillis - encounterHandoffStartedAtMillis >= timeoutMillis) {
            clearEncounterHandoffHold();
            return EncounterHandoffRelease.TIMEOUT;
        }
        return EncounterHandoffRelease.NONE;
    }

    private void clearEncounterHandoffHold() {
        if(encounterHandoffHold)coop.presence.Flight.log("PAUSE","ENCOUNTER_RELEASE","WRITE","INFO","ENCOUNTER","","",encounterHandoffPlayer,"","screen",encounterHandoffScreenObserved,"observed",encounterHandoffBattleObserved);
        encounterHandoffHold = false;
        encounterHandoffPlayer = "";
        encounterHandoffScreenObserved = false;
        encounterHandoffBattleObserved = false;
        encounterHandoffStartedAtMillis = Long.MIN_VALUE;
    }

    /** The host-authoritative effective pause: the OR of all intents. */
    public synchronized boolean effectivePaused() {
        String first;boolean effective;
        if((effective=hostPauseIntent))first="HOST_MANUAL";
        else if((effective=hostScreenPauseIntent))first="HOST_SCREEN";
        else if((effective=guestKeyPauseIntent()))first="GUEST_MANUAL";
        else if((effective=guestScreenPauseIntent()))first="GUEST_SCREEN";
        else if((effective=eitherInCombat))first="COMBAT";
        else if((effective=reconnectHold))first="RECONNECT";
        else if((effective=encounterHandoffHold))first="ENCOUNTER";
        else first="NONE";
        if(coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","PAUSE_EFFECTIVE","CHANGE","INFO",first,"","","","",
                "scopeId",coop.presence.Flight.ref(this),"actual",effective,"paused",effective,"holder",first,"held",hostPauseIntent,"layer",hostScreenPauseIntent,
                "overlap",hostPauseIntent&&hostScreenPauseIntent,"entered",eitherInCombat,
                "reconnect",reconnectHold,"controlHeld",encounterHandoffHold,"shortCircuit",effective);
        return effective;
    }

    /* ===================== Guest side ===================== */

    /**
     * Guest pressed the pause key. Records a pending press; the pump forwards it next frame as the
     * opposite of the observed pause state. Not stored as a sticky intent so a host force-clear can
     * never desync the two.
     */
    public synchronized void recordGuestPauseKeyPress() {
        pendingGuestKeyPress = true;
        coop.presence.Flight.log("INPUT","GUEST_PAUSE_ACTION","CALLBACK","INFO","BOUND_ACTION","","","","");
    }

    /** Pump: consume a pending guest pause-key press (true once per press). */
    public synchronized boolean consumeGuestKeyPress() {
        boolean pending = pendingGuestKeyPress;
        pendingGuestKeyPress = false;
        return pending;
    }

    /** The manual pause value to send for a key press: the opposite of what the guest observes. */
    public synchronized boolean desiredKeyPause() {
        return !observedPaused;
    }

    /**
     * Guest: update the local screen-open level. Returns true if it changed (and therefore needs to be
     * forwarded to the host).
     */
    public synchronized boolean updateGuestScreenLevel(boolean open) {
        if (open == guestScreenLevel) {
            return false;
        }
        boolean before=guestScreenLevel;
        guestScreenLevel = open;
        if(before!=guestScreenLevel)pauseTransition("LOCAL_GUEST_SCREEN",before,guestScreenLevel);
        return true;
    }

    public synchronized boolean guestScreenLevel() {
        return guestScreenLevel;
    }

    /** Record the pause state this client currently observes on its own clock. */
    public synchronized void setObservedPaused(boolean paused) {
        boolean before=observedPaused;
        observedPaused = paused;
        if(before!=observedPaused)pauseTransition("CLOCK_OBSERVED",before,observedPaused);
    }

    public synchronized boolean observedPaused() {
        return observedPaused;
    }

    /** Next monotonic seq for an outgoing {@code PAUSE_INTENT} (last-writer-wins on the host). */
    public synchronized long nextLocalSeq() {
        return ++localSeqCounter;
    }

    /** Clear all transient intent state on session end so nothing leaks across sessions. */
    public synchronized void reset() {
        guestsInCombat=java.util.Set.of();
        hostPauseIntent = false;
        hostScreenPauseIntent = false;
        guestIntents.clear();
        eitherInCombat = false;
        reconnectHold = false;
        clearEncounterHandoffHold();
        guestScreenLevel = false;
        pendingGuestKeyPress = false;
        localSeqCounter = 0L;
        observedPaused = false;
    }
}
