package coop.career;

import coop.career.CareerBoard.Card;
import coop.net.CoopJson;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;

import static org.junit.jupiter.api.Assertions.*;

class NexAllianceBallotsTest {
    @Test
    void factionVotesAndHostReceiptSurviveReloadWithFourPlayers() {
        var f = new Fixture();
        var offer = f.one("A");
        assertEquals("和平提议已保存，发起势力投赞成", f.ballots.act("A", offer, "PROPOSE"));
        assertTrue(f.ballots.cards("C").isEmpty());
        var voteB = f.one("B");
        assertTrue(f.ballots.act("B", voteB, "APPROVE").contains("权限"));
        assertEquals("本人势力的表决已保存", f.ballots.act("B", voteB, "NO"));
        assertTrue(f.ballots.act("B", voteB, "YES").contains("版本"));
        assertEquals(0, f.epoch);
        f.reopen();
        assertFalse(f.one("B").choices().stream().anyMatch(choice -> "NO".equals(choice.id())));
        assertEquals("和平提议未获多数", f.ballots.act("H", f.one("H"), "APPROVE"));
        assertEquals(Map.of("left", "YES", "right", "NO"), f.sent);
        f.reopen();
        assertEquals("表决已结束", f.ballots.act("H", f.one("H"), "APPROVE"));
        assertEquals(1, f.epoch);
    }

    @Test
    void proposalCanReachNativeGatewayOnceWithAnAffirmativeAndAbstention() {
        var f = new Fixture();
        f.ballots.act("A", f.one("A"), "PROPOSE");
        f.ballots.act("B", f.one("B"), "ABSTAIN");
        assertEquals("和平提议通过", f.ballots.act("H", f.one("H"), "APPROVE"));
        assertEquals(Map.of("left", "YES", "right", "ABSTAIN"), f.sent);
        assertEquals(1, f.epoch);
    }

    @Test
    void changedRepresentativesRejectAnOldBallotEvenInSameAlliance() {
        var f = new Fixture();
        f.ballots.act("A", f.one("A"), "PROPOSE");
        var former = f.one("B");
        f.seats = Map.of("left", "A", "right", "C");
        assertTrue(f.ballots.act("B", former, "YES").contains("版本"));
        assertTrue(f.ballots.act("C", former, "YES").contains("版本"));
        assertEquals("势力身份或关系已变化", f.one("H").state());
        assertEquals("提议已撤销", f.ballots.act("H", f.one("H"), "CANCEL"));
        assertEquals(0, f.epoch);
    }

    @Test
    void partiallyAppliedNativeResultRemainsReviewAcrossReloadWithoutReplay() {
        var f = new Fixture();
        f.ballots.act("A", f.one("A"), "PROPOSE");
        f.ballots.act("B", f.one("B"), "YES");
        f.throwAfterNativeWrite = true;
        assertEquals("原生联盟状态待核对", f.ballots.act("H", f.one("H"), "APPROVE"));
        f.reopen();
        f.ballots.advance();
        assertEquals("原生结果待核对", f.one("H").state());
        assertTrue(f.ballots.act("H", f.one("H"), "RECHECK").contains("原生结局"));
        assertEquals("原生结果待核对",f.one("H").state());
        assertTrue(f.ballots.act("H", f.one("H"), "ARCHIVE").contains("保留原票"));
        assertEquals(1, f.epoch);
    }

    @Test
    void anOpenPeaceBallotFromBeforeTheMotionFieldCanResumeWithTheSameCardRevision() {
        var f = new Fixture();
        f.ballots.act("A", f.one("A"), "PROPOSE");
        String revision = f.one("B").revision();
        var stored = CareerBoard.table(f.save, "nexAllianceBallots");
        var row = stored.entrySet().iterator().next();
        var proposal = new LinkedHashMap<>(CoopJson.parseObject(row.getValue()));
        var legacyTopic = new LinkedHashMap<>(map(proposal.get("topic")));
        legacyTopic.remove("motion");
        legacyTopic.remove("oppositeAlliance");
        legacyTopic.remove("oppositeSeats");
        proposal.put("topic", legacyTopic);
        row.setValue(json(proposal));
        f.reopen();
        assertEquals(revision, f.one("B").revision());
        assertEquals("本人势力的表决已保存", f.ballots.act("B", f.one("B"), "ABSTAIN"));
        assertEquals("和平提议通过", f.ballots.act("H", f.one("H"), "APPROVE"));
        assertEquals(1, f.epoch);
    }

    private static final class Fixture implements NexAllianceBallots.Native {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Set<String> room = Set.of("H", "A", "B", "C");
        Map<String, String> seats = Map.of("left", "A", "right", "B");
        NexAllianceBallots ballots;
        int epoch;
        boolean throwAfterNativeWrite;
        Map<String, String> sent;

        Fixture() { reopen(); }

        void reopen() { ballots = new NexAllianceBallots(save, "H", () -> room, this); }

        Card one(String owner) {
            var cards = ballots.cards(owner);
            assertEquals(1, cards.size(), cards.toString());
            return cards.get(0);
        }

        public Set<String> targets(String actor) { return "A".equals(actor) ? Set.of("other") : Set.of(); }

        public NexAllianceBallots.Topic topic(String actor, String target, Set<String> room) {
            return "A".equals(actor) && "other".equals(target)
                    ? new NexAllianceBallots.Topic("native-alliance", "left", "other", "和平决议", seats, "initial",
                            NexAllianceBallots.Motion.PEACE)
                    : null;
        }

        public boolean submit(NexAllianceBallots.Topic topic, Map<String, String> votes) {
            sent = votes;
            epoch++;
            if (throwAfterNativeWrite) throw new IllegalStateException("simulated fault after native change");
            return true;
        }
    }
}
