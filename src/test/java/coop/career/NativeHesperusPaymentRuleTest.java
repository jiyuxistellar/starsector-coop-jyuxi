package coop.career;

import org.junit.jupiter.api.Test;

import static coop.career.NativeHesperusBribes.AttitudeAction.*;
import static coop.career.NativeHesperusBribes.attitudeAction;
import static org.junit.jupiter.api.Assertions.*;

class NativeHesperusPaymentRuleTest {
    @Test
    void eligibilityDeterminesWhetherAnUnsentEffectCanBeQueuedOrRefunded() {
        assertEquals(QUEUE, attitudeAction("PENDING", true, false));
        assertEquals(REFUND, attitudeAction("PENDING", false, false));
        assertEquals(WAIT, attitudeAction("PENDING", false, true));
    }

    @Test
    void aConclusiveReceiptTakesPrecedenceOverTheCurrentDockingState() {
        assertEquals(CONFIRM, attitudeAction("APPLIED", false, true));
        assertEquals(REFUND, attitudeAction("REFUSED", true, true));
        assertEquals(REVIEW, attitudeAction("REVIEW", true, true));
    }
}
