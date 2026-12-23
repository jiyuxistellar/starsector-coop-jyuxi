package coop.career;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FalseIdolsChoicesTest {
    @Test void tartessusOutcomesDependOnTheActionAndTheOriginalSedgeWound() {
        for (boolean sedge : List.of(false, true)) {
            assertEquals(new FalseIdolsChoices.Disposition(false, false, true), FalseIdolsChoices.result("NO_MOVE", sedge));
            assertEquals(new FalseIdolsChoices.Disposition(false, false, true), FalseIdolsChoices.result("SHOVE", sedge));
            assertEquals(new FalseIdolsChoices.Disposition(true, sedge, false), FalseIdolsChoices.result("HELP", sedge));
            assertEquals(new FalseIdolsChoices.Disposition(true, sedge, !sedge), FalseIdolsChoices.result("RESTRAIN", sedge));
        }
    }
    @Test void eachOriginalDepositHasAnExactPortAmountAndReversal() {
        String key = "false-idols." + UUID.randomUUID();
        var paths = List.of("BUY_COLONY", "BUY_LEAGUE", "BUY_CHURCH");
        var credits = List.of(200000, 225000, 250000);
        for (int i = 0; i < paths.size(); i++) {
            assertTrue(FalseIdolsChoices.validDeposit(key + ".deposit", paths.get(i), "olinadu", -credits.get(i)));
            assertTrue(FalseIdolsChoices.validDeposit(key + ".refund", paths.get(i), "olinadu", credits.get(i)));
            assertFalse(FalseIdolsChoices.validDeposit(key + ".deposit", paths.get(i), "tartessus", -credits.get(i)));
            assertFalse(FalseIdolsChoices.validDeposit(key + ".refund", paths.get(i), "olinadu", -credits.get(i)));
            assertFalse(FalseIdolsChoices.validDeposit(key + ".deposit", paths.get(i), "olinadu", -credits.get((i + 1) % paths.size())));
        }
    }
}
