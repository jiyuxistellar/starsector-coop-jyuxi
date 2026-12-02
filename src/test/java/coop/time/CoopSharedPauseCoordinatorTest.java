package coop.time;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopSharedPauseCoordinatorTest {

    @Test
    void effectivePausedIsOrOfHostGuestKeyGuestScreenAndCombatIntents() {
        for (int mask = 0; mask < 16; mask++) {
            boolean host = (mask & 1) != 0;
            boolean key = (mask & 2) != 0;
            boolean screen = (mask & 4) != 0;
            boolean combat = (mask & 8) != 0;

            CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
            coordinator.setHostPauseIntent(host);
            // Distinct, increasing seqs so both guest intents are applied (last-writer-wins debounce).
            coordinator.applyGuestKeyPauseIntent(key, 1L);
            coordinator.applyGuestScreenPauseIntent(screen, 2L);
            coordinator.setEitherInCombat(combat);

            boolean expected = host || key || screen || combat;
            assertEquals(expected, coordinator.effectivePaused(),
                    "host=" + host + " key=" + key + " screen=" + screen + " combat=" + combat);
        }
    }

    @Test
    void guestPauseKeyPressIsForwardedAsOppositeOfObservedState() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();

        // Running -> a press wants to pause.
        coordinator.setObservedPaused(false);
        coordinator.recordGuestPauseKeyPress();
        assertTrue(coordinator.consumeGuestKeyPress());
        assertTrue(coordinator.desiredKeyPause());
        // Press is consumed once.
        assertFalse(coordinator.consumeGuestKeyPress());

        // Paused -> a press wants to run.
        coordinator.setObservedPaused(true);
        coordinator.recordGuestPauseKeyPress();
        assertTrue(coordinator.consumeGuestKeyPress());
        assertFalse(coordinator.desiredKeyPause());
    }

    @Test
    void guestScreenLevelChangeDetection() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();

        assertTrue(coordinator.updateGuestScreenLevel(true));   // opened -> changed
        assertFalse(coordinator.updateGuestScreenLevel(true));  // still open -> no change
        assertTrue(coordinator.updateGuestScreenLevel(false));  // closed -> changed
        assertFalse(coordinator.updateGuestScreenLevel(false)); // still closed -> no change
    }

    @Test
    void hostMayOverrideGuestKeyPauseButNotGuestScreenPause() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.applyGuestKeyPauseIntent(true, 1L);
        coordinator.applyGuestScreenPauseIntent(true, 2L);
        coordinator.setObservedPaused(true);

        // Host taps pause while paused: clears its own intent + the guest's manual (key) pause...
        coordinator.onHostPauseKey();

        assertFalse(coordinator.hostPauseIntent());
        assertFalse(coordinator.guestKeyPauseIntent());
        // ...but the guest's screen pause survives, so the world stays paused.
        assertTrue(coordinator.guestScreenPauseIntent());
        assertTrue(coordinator.effectivePaused());
    }

    @Test
    void hostPauseKeyAssertsPauseWhenRunning() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setObservedPaused(false);

        coordinator.onHostPauseKey();

        assertTrue(coordinator.hostPauseIntent());
        assertTrue(coordinator.effectivePaused());
    }

    @Test
    void guestPauseIntentAppliesLastWriterWinsBySeq() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();

        assertTrue(coordinator.applyGuestKeyPauseIntent(true, 5L));
        assertTrue(coordinator.guestKeyPauseIntent());

        // Stale (lower) seq is ignored.
        assertFalse(coordinator.applyGuestKeyPauseIntent(false, 3L));
        assertTrue(coordinator.guestKeyPauseIntent());

        // Equal seq is ignored.
        assertFalse(coordinator.applyGuestKeyPauseIntent(false, 5L));
        assertTrue(coordinator.guestKeyPauseIntent());

        // Newer seq wins (and the seq counter is shared with screen intents).
        assertTrue(coordinator.applyGuestScreenPauseIntent(true, 6L));
        assertFalse(coordinator.applyGuestKeyPauseIntent(false, 6L));
        assertTrue(coordinator.applyGuestKeyPauseIntent(false, 7L));
        assertFalse(coordinator.guestKeyPauseIntent());
    }

    @Test
    void forceClearGuestKeyPauseLeavesScreenPause() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.applyGuestKeyPauseIntent(true, 1L);
        coordinator.applyGuestScreenPauseIntent(true, 2L);

        coordinator.forceClearGuestKeyPauseIntent();

        assertFalse(coordinator.guestKeyPauseIntent());
        assertTrue(coordinator.guestScreenPauseIntent());
    }

    @Test
    void nextLocalSeqIsMonotonic() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        assertEquals(1L, coordinator.nextLocalSeq());
        assertEquals(2L, coordinator.nextLocalSeq());
        assertEquals(3L, coordinator.nextLocalSeq());
    }

    @Test
    void resetClearsAllIntentState() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setHostPauseIntent(true);
        coordinator.applyGuestKeyPauseIntent(true, 9L);
        coordinator.applyGuestScreenPauseIntent(true, 10L);
        coordinator.setEitherInCombat(true);
        coordinator.updateGuestScreenLevel(true);
        coordinator.recordGuestPauseKeyPress();
        coordinator.setObservedPaused(true);
        coordinator.nextLocalSeq();

        coordinator.reset();

        assertFalse(coordinator.hostPauseIntent());
        assertFalse(coordinator.guestKeyPauseIntent());
        assertFalse(coordinator.guestScreenPauseIntent());
        assertFalse(coordinator.eitherInCombat());
        assertFalse(coordinator.guestScreenLevel());
        assertFalse(coordinator.consumeGuestKeyPress());
        assertFalse(coordinator.observedPaused());
        assertFalse(coordinator.effectivePaused());
        // The applied-seq tracker is reset, so the next intent (any seq) is accepted again.
        assertTrue(coordinator.applyGuestKeyPauseIntent(true, 1L));
        assertEquals(1L, coordinator.nextLocalSeq());
    }

    @Test
    void guestKeyPressDoesNotQueueAPhantomPauseWhileHostHoldsTheWorldPaused() {
        // Regression: host holds the world paused; the guest taps pause meaning "let me run". The
        // forwarded value is the opposite of the observed (paused) state -> false, so no phantom pause
        // is asserted on the host.
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setObservedPaused(true); // guest clock mirrors the host's paused clock

        coordinator.recordGuestPauseKeyPress();

        assertTrue(coordinator.consumeGuestKeyPress());
        assertFalse(coordinator.desiredKeyPause());
    }

    @Test
    void pauseIntentsAndSequenceWatermarksAreIndependentPerPlayer() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();

        // Guest A has a high sequence number; that must not make Guest B's fresh sequence look stale.
        assertTrue(coordinator.applyGuestKeyPauseIntent("guest-a", true, 900L));
        assertTrue(coordinator.applyGuestScreenPauseIntent("guest-b", true, 1L));
        assertTrue(coordinator.effectivePaused());
        assertTrue(coordinator.guestKeyPauseIntent("guest-a"));
        assertFalse(coordinator.guestKeyPauseIntent("guest-b"));
        assertTrue(coordinator.guestScreenPauseIntent("guest-b"));
        assertFalse(coordinator.guestScreenPauseIntent("guest-a"));

        // Releasing Guest B's screen cannot release Guest A's manual pause.
        assertTrue(coordinator.applyGuestScreenPauseIntent("guest-b", false, 2L));
        assertTrue(coordinator.effectivePaused());
        assertFalse(coordinator.applyGuestKeyPauseIntent("guest-b", false, 1L),
                "equal/stale sequence is rejected for that sender only");
        assertTrue(coordinator.guestKeyPauseIntent("guest-a"));

        // Guest B's low sequence is independent from Guest A's high watermark.
        assertTrue(coordinator.applyGuestKeyPauseIntent("guest-b", true, 3L));
        assertTrue(coordinator.guestKeyPauseIntent("guest-b"));
    }

    @Test
    void hostPauseOverrideClearsAllManualIntentsButLeavesEveryScreenPause() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.applyGuestKeyPauseIntent("guest-a", true, 1L);
        coordinator.applyGuestKeyPauseIntent("guest-b", true, 1L);
        coordinator.applyGuestScreenPauseIntent("guest-b", true, 2L);
        coordinator.setObservedPaused(true);

        coordinator.onHostPauseKey();

        assertFalse(coordinator.guestKeyPauseIntent("guest-a"));
        assertFalse(coordinator.guestKeyPauseIntent("guest-b"));
        assertTrue(coordinator.guestScreenPauseIntent("guest-b"));
        assertTrue(coordinator.effectivePaused(), "Guest B's blocking screen still holds the world");
    }

    @Test
    void resettingOrRemovingOnePeerDoesNotChangeOtherPeerPauseState() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.applyGuestKeyPauseIntent("guest-a", true, 40L);
        coordinator.applyGuestKeyPauseIntent("guest-b", true, 2L);

        coordinator.resetGuestIntentWatermark("guest-b");
        assertTrue(coordinator.applyGuestScreenPauseIntent("guest-b", false, 1L));
        assertTrue(coordinator.guestKeyPauseIntent("guest-a"));
        assertTrue(coordinator.effectivePaused());

        assertTrue(coordinator.removeGuestIntent("guest-b"));
        assertFalse(coordinator.removeGuestIntent("guest-b"));
        assertFalse(coordinator.guestKeyPauseIntent("guest-b"));
        assertTrue(coordinator.guestKeyPauseIntent("guest-a"));
        assertTrue(coordinator.effectivePaused());
    }

    @Test
    void pauseIntentMessageRoundTrips() {
        CoopMessages.Message message = CoopMessages.pauseIntent(
                "session-z", 4L, 7000L, CoopMessages.PauseSource.KEY, true, 11L);
        CoopMessages.Message decoded = CoopMessages.decode(CoopMessages.encode(message));

        assertEquals(CoopMessages.Type.PAUSE_INTENT, decoded.type());
        assertEquals("session-z", decoded.sessionId());
        assertEquals(4L, decoded.seq());
        assertEquals(7000L, decoded.sentAtMillis());
        assertEquals("KEY", CoopMessages.requiredPayloadString(decoded, "source"));
        assertEquals("true", CoopMessages.requiredPayloadString(decoded, "paused"));
        assertEquals(11L, CoopMessages.requiredPayloadLong(decoded, "intentSeq"));
    }

    // ---- Phase 20.2 reconnect hold ----------------------------------------------------------------

    @Test
    void theReconnectHoldPausesTheWorldAndNoPauseKeyClearsIt() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setReconnectHold(true);

        assertTrue(coordinator.reconnectHold());
        assertTrue(coordinator.effectivePaused());

        // The host tapping pause resolves against the observed (paused) clock and clears its own
        // intent -- but the hold is not a player's choice and survives.
        coordinator.setObservedPaused(true);
        coordinator.onHostPauseKey();

        assertFalse(coordinator.hostPauseIntent());
        assertTrue(coordinator.effectivePaused(), "only the grace window closing releases the hold");

        coordinator.setReconnectHold(false);
        assertFalse(coordinator.effectivePaused());
    }

    @Test
    void aSessionResetClearsTheReconnectHoldWithEverythingElse() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setReconnectHold(true);

        coordinator.reset();

        assertFalse(coordinator.reconnectHold());
        assertFalse(coordinator.effectivePaused());
    }
    @Test
    void encounterHandoffHoldTransfersToGuestScreenAndDoesNotLeaveAStickyPause() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setEncounterHandoffHold(true, 1_000L);

        assertTrue(coordinator.encounterHandoffHold());
        assertTrue(coordinator.effectivePaused(), "host should hold the clock before the guest screen packet arrives");
        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.NONE,
                coordinator.advanceEncounterHandoffHold(1_100L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));

        assertTrue(coordinator.applyGuestScreenPauseIntent("guest-a", true, 1L));
        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.GUEST_SCREEN_OBSERVED,
                coordinator.advanceEncounterHandoffHold(1_200L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));
        assertFalse(coordinator.encounterHandoffHold());
        assertTrue(coordinator.effectivePaused(), "the guest screen intent takes over the pause without a gap");

        assertTrue(coordinator.applyGuestScreenPauseIntent("guest-a", false, 2L));
        assertFalse(coordinator.effectivePaused(), "closing the guest dialog releases the shared clock");
        assertFalse(coordinator.hostPauseIntent(), "the safety hold must not become a sticky host pause");
    }

    @Test
    void beginningHandoffPreservesAnAlreadyPausedCampaignNotRepresentedByAnyIntent() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();

        boolean captured = coordinator.beginEncounterHandoffHold(true, 10_000L);

        assertTrue(captured, "an external/vanilla pause must be captured before installing the safety hold");
        assertTrue(coordinator.hostPauseIntent());
        assertTrue(coordinator.encounterHandoffHold());
        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.TIMEOUT,
                coordinator.advanceEncounterHandoffHold(40_000L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));
        assertTrue(coordinator.effectivePaused(), "timeout must not resume over the pre-existing pause");
        assertTrue(coordinator.hostPauseIntent());
    }

    @Test
    void beginningHandoffDoesNotCreateStickyHostPauseWhenCampaignWasRunning() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();

        boolean captured = coordinator.beginEncounterHandoffHold(false, 10_000L);

        assertFalse(captured);
        assertFalse(coordinator.hostPauseIntent());
        assertTrue(coordinator.encounterHandoffHold());
        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.TIMEOUT,
                coordinator.advanceEncounterHandoffHold(40_000L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));
        assertFalse(coordinator.effectivePaused(), "an expired temporary hold must not remain sticky");
    }

    @Test
    void encounterHandoffHoldHasADeadlineWhenTheGuestNeverOpensADialog() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setEncounterHandoffHold(true, 10_000L);

        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.NONE,
                coordinator.advanceEncounterHandoffHold(39_999L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));
        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.TIMEOUT,
                coordinator.advanceEncounterHandoffHold(40_000L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));
        assertFalse(coordinator.effectivePaused(), "a lost handoff must not pause the campaign forever");
    }

    @Test
    void encounterHandoffHoldTransfersToBattleIntent() {
        CoopSharedPauseCoordinator coordinator = new CoopSharedPauseCoordinator();
        coordinator.setEncounterHandoffHold(true, 10_000L);
        coordinator.setEitherInCombat(true);

        assertEquals(CoopSharedPauseCoordinator.EncounterHandoffRelease.BATTLE_STARTED,
                coordinator.advanceEncounterHandoffHold(10_100L,
                        CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS));
        assertTrue(coordinator.effectivePaused(), "combat intent remains after the handoff hold releases");

        coordinator.setEitherInCombat(false);
        assertFalse(coordinator.effectivePaused());
    }

}
