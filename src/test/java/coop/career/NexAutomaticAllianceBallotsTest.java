package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class NexAutomaticAllianceBallotsTest {
    private final SectorAPI previous = Global.getSector();

    @AfterEach void restore() { Global.setSector(previous); }

    @Test void actualNativeNpcDispatchedVoteUsesCurrentSeatsInAColdRuntime() throws Exception {
        // A fresh process is required because defining the native class precedes its first use.
        var javaPath = java.nio.file.Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        var process = new ProcessBuilder(javaPath.toString(), "-Djava.awt.headless=true", "-cp",
                System.getProperty("java.class.path"), NexNativeAutomaticVoteProof.class.getName())
                .redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS), "cold native vote test timeout");
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.contains("stock tie published once"), output);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Test void authenticatedSeatsCanBothRespondToTheirOriginalCardsAndTheVoteOnlyCommitsOnce() {
        var f = new Fixture();
        assertTrue(f.ledger.offer("origin", "rival", true));
        assertTrue(f.ledger.offer("origin", "rival", true));
        assertTrue(f.ledger.cards("spectator").isEmpty());
        var first = f.ledger.cards("A").get(0);
        var second = f.ledger.cards("B").get(0);
        assertTrue(f.ledger.act("spectator", first, "YES").contains("变化"));
        assertTrue(f.ledger.act("A", first, "NO").contains("已保存"));
        assertTrue(f.ledger.act("A", first, "YES").contains("变化"));
        assertTrue(f.ledger.act("B", second, "ABSTAIN").contains("已保存"));
        f.ledger.advance();
        f.ledger.advance();
        assertEquals(List.of(Map.of("faction-a", "NO", "faction-b", "ABSTAIN")), f.commits);
        assertEquals("原版表决已提交", f.ledger.cards("H").get(0).state());
    }

    @Test void saveReloadTimeoutCountsAuthenticatedVotesFromDepartedPlayers() {
        var f = new Fixture();
        assertTrue(f.ledger.offer("origin", "rival", true));
        var card = f.ledger.cards("A").get(0);
        assertTrue(f.ledger.act("A", card, "YES").contains("已保存"));
        f.room = Set.of("H", "B");
        f.reopen();
        f.now = 44_999;
        f.ledger.advance();
        assertTrue(f.commits.isEmpty());
        f.now = 45_000;
        f.ledger.advance();
        assertEquals(List.of(Map.of("faction-a", "YES")), f.commits);
        f.reopen();
        f.ledger.advance();
        assertEquals(1, f.commits.size());
    }

    @Test void incompatibleRosterDefaultsToOriginalNpcAndReversedMotionExpires() {
        var f = new Fixture();
        assertTrue(f.ledger.offer("origin", "rival", true));
        f.ledger.act("A", f.ledger.cards("A").get(0), "NO");
        f.roster = "different-alliance";
        f.ledger.advance();
        assertEquals(List.of(Map.of()), f.commits);
        assertTrue(f.ledger.offer("origin", "rival", true));
        f.hostile = false;
        f.ledger.advance();
        assertEquals(1, f.commits.size());
        assertEquals("原版议案已失效", f.ledger.cards("H").get(1).state());
    }

    @Test void teardownResumesPendingNpcAndUnknownNativeOutcomeCannotReplay() {
        var f = new Fixture();
        assertTrue(f.ledger.offer("origin", "rival", true));
        f.fail = true;
        f.ledger.release();
        f.reopen();
        f.ledger.advance();
        assertEquals(List.of(Map.of()), f.commits);
        assertEquals("原版结算待核对", f.ledger.cards("H").get(0).state());
    }

    private static final class Fixture implements NexAutomaticAllianceBallots.Native {
        final Map<String, Object> save = new LinkedHashMap<>();
        final List<Map<String, String>> commits = new ArrayList<>();
        final SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (object, method, args) ->
                        "getPersistentData".equals(method.getName()) ? save : null);
        Set<String> room = Set.of("H", "A", "B", "spectator");
        String roster = "alliance";
        boolean hostile = true;
        boolean fail;
        long now;
        NexAutomaticAllianceBallots ledger;

        Fixture() {
            Global.setSector(sector);
            reopen();
        }

        void reopen() {
            ledger = new NexAutomaticAllianceBallots(sector, "H", () -> room, () -> true, () -> now, this);
        }

        @Override public NexAutomaticAllianceBallots.Snapshot snapshot(
                String source, String target, boolean war, Set<String> room) {
            if (war != hostile) return null;
            var seats = new TreeMap<String, String>();
            if (room.contains("A")) seats.put("faction-a", "A");
            if (room.contains("B")) seats.put("faction-b", "B");
            return new NexAutomaticAllianceBallots.Snapshot(roster, "原版宣战", seats);
        }

        @Override public void commit(String source, String target, boolean war, Map<String, String> ballots) {
            commits.add(Map.copyOf(ballots));
            if (fail) throw new IllegalStateException("Native receipt was interrupted");
        }
    }
}
