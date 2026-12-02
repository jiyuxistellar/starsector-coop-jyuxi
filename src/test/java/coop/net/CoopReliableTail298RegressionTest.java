package coop.net;
import org.junit.jupiter.api.Test;
/** Reuses three unchanged, finite existing dispatcher regressions without selecting the entire
 * historic pump suite. The original assertions and fixture setup/cleanup all execute. */
class CoopReliableTail298RegressionTest {
    @Test void aValidReplayAheadOfResumeAcceptanceStillAppliesExactlyOnce() {
        var existing=new CoopNetPumpTest();existing.stubSettings();
        try {existing.aReplayThatArrivesAheadOfTheResumeAcceptIsAppliedOnceRatherThanDropped();}
        finally {existing.clearGlobalSector();}
    }
    @Test void replacementTrafficCannotBorrowTheDyingConnectionsProof() {
        var existing=new CoopNetPumpTest();existing.stubSettings();
        try {existing.aReplacementConnectionsTrafficIsIgnoredWhileTheDeadTailIsStillApplied();}
        finally {existing.clearGlobalSector();}
    }
    @Test void aPlainDisconnectRetainsTheAlreadyProvedTail() {
        var existing=new CoopNetPumpTest();existing.stubSettings();
        try {existing.aPlainDisconnectStillAppliesTheDeadConnectionsQueuedTail();}
        finally {existing.clearGlobalSector();}
    }
}
