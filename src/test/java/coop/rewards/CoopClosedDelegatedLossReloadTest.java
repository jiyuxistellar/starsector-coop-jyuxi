package coop.rewards;

import coop.career.CoopEncounterRounds;
import coop.combat.CoopAllyBattleOutcome;
import coop.net.CoopMessages;
import coop.rewards.CoopRewardJson.ArrayValue;
import coop.rewards.CoopRewardJson.ObjectValue;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static coop.rewards.CoopD11BKExperienceTest.body;
import static coop.rewards.CoopD11BKExperienceTest.message;
import static org.junit.jupiter.api.Assertions.*;

class CoopClosedDelegatedLossReloadTest {
    private static final String ROUND = "saved-delegated-round";
    private static final String JOURNAL = "coop.delegatedBattleJournal.v1";

    @Test
    void exactClosedLossReplaysAfterHostReloadWithoutATacticalRoomOrOriginalAuthorityOnline() {
        try (var party = new CoopD11AHRewardAuthorityTest.Party()) {
            var settled = prepare(party);
            var journal = settled.journal();
            journal.put(ROUND + ":phase", "RETURN_READY");
            offer(party, settled.loss());
            assertFalse(sentToOwner(party, "LOSS_STATE"));

            journal.put(ROUND + ":phase", "CLOSED");
            journal.put(ROUND + ":settlement", "READY");
            party.host.use();
            party.host.rewards.commitBattleSettlement(settled.permit());
            party.host.net.queue.clear();
            party.host.rewards = new CoopSharedRewardService(party.host.net, party.host.session);

            var receipts = new java.util.HashSet<String>();
            party.b.rewards.setLossReady(receipts::contains);
            party.b.rewards.setLossHandler(report -> {
                var actual = CoopMessages.parseAllyBattleResult(report);
                assertEquals(List.of("original-hull"), actual.outcome().destroyedMemberIds());
                assertTrue(receipts.add(actual.ledgerId()), "settled replay must not reapply an owner receipt");
            });
            party.host.rewards.tick();
            assertTrue(sentToOwner(party, "LOSS_STATE"));
            assertFalse(party.host.net.queue.stream().anyMatch(row -> row.to().equals(party.c.id())));
            party.deliver(party.host, party.b);
            party.deliver(party.b, party.host);
            assertEquals(Set.of(settled.loss().getString("ledger")), receipts);
            assertTrue(((java.util.Map<?,?>)party.host.world.saved.get(CoopRewardLossDelivery.OUT)).isEmpty());
        }
    }

    @Test
    void neitherClosedWithoutPermitSettlementNorDifferentExactPayloadCanReplay() {
        for (boolean settledPermit : List.of(false,true)) {
            try (var party = new CoopD11AHRewardAuthorityTest.Party()) {
                var saved = prepare(party);
                saved.journal().put(ROUND + ":settlement", "READY");
                if (settledPermit) {
                    party.host.rewards.commitBattleSettlement(saved.permit());
                    saved.journal().put(ROUND + ":loss:" + party.b.id(), saved.loss().getString("payload") + " ");
                }
                offer(party, saved.loss());
                party.host.net.queue.clear();
                party.host.rewards = new CoopSharedRewardService(party.host.net, party.host.session);
                party.host.rewards.tick();
                assertFalse(sentToOwner(party, "LOSS_STATE"));
            }
        }
    }

    @Test
    void aDirectOnlyLossRebuildsTheHostOutboxAndAnOriginalProducerRetryCannotApplyItAgain() {
        try (var party = new CoopD11AHRewardAuthorityTest.Party()) {
            var saved = prepare(party);
            saved.journal().put(ROUND + ":settlement", "READY");
            party.host.rewards.commitBattleSettlement(saved.permit());
            assertFalse(party.host.world.saved.containsKey(CoopRewardLossDelivery.OUT));
            party.host.net.queue.clear();
            party.host.rewards = new CoopSharedRewardService(party.host.net, party.host.session);

            var receipts = new java.util.HashSet<String>();
            party.b.rewards.setLossReady(receipts::contains);
            party.b.rewards.setLossHandler(report -> assertTrue(receipts.add(CoopMessages.parseAllyBattleResult(report).ledgerId())));
            party.host.rewards.tick();
            assertTrue(sentToOwner(party, "LOSS_STATE"));
            party.deliver(party.host, party.b);
            party.deliver(party.b, party.host);
            assertEquals(Set.of(saved.loss().getString("ledger")), receipts);

            saved.loss().put("players", new ArrayValue(List.of(party.b.id(),party.a.id())));
            offer(party, saved.loss());
            assertFalse(sentToOwner(party, "LOSS_STATE"));
            assertTrue(party.host.net.queue.stream().anyMatch(row -> row.to().equals(party.a.id())
                    &&body(row.message()).getString("action").equals("LOSS_ACK")));
            assertEquals(1, receipts.size());
        }
    }

    private record Saved(String permit,ObjectValue loss,LinkedHashMap<String,String> journal) {}

    private static Saved prepare(CoopD11AHRewardAuthorityTest.Party party) {
        String authority = party.host.id(), producer = party.a.id(), owner = party.b.id();
        var players = Set.of(producer, owner);
        String permit = party.host.rewards.authorizeSharedBattle("spent-target", producer, players, ROUND);
        party.host.rewards.sealBattleParticipants(permit, players);
        CoopEncounterRounds.seal(party.host.world.saved, ROUND, "", producer, producer, players, Set.of("spent-target"));
        String ledger = "shared:" + ROUND + ":" + owner;
        fromHost(party);
        String payload = CoopMessages.allyBattleResult(party.host.session.sessionId(), 1, 1, ledger, producer,
                new CoopAllyBattleOutcome(owner, List.of("original-hull"), List.of())).payloadJson();
        var journal = new LinkedHashMap<String,String>();
        journal.put(ROUND + ":phase", "CLOSED");
        journal.put(ROUND + ":loss:" + owner, payload);
        party.host.world.saved.put(JOURNAL, journal);
        var row = new ObjectValue().put("ledger",ledger).put("authority",authority).put("producer",producer)
                .put("owner",owner).put("battle",ROUND).put("permit",permit).put("players",new ArrayValue(players))
                .put("payload",payload);
        return new Saved(permit,row,journal);
    }

    private static void fromHost(CoopD11AHRewardAuthorityTest.Party party) {
        party.deliver(party.host, party.b);
        party.host.use();
    }

    private static void offer(CoopD11AHRewardAuthorityTest.Party party,ObjectValue loss) {
        party.host.use();
        party.host.rewards.handle(message(party.a,new ObjectValue().put("action","LOSS_OFFER").put("loss",loss)));
    }

    private static boolean sentToOwner(CoopD11AHRewardAuthorityTest.Party party,String action) {
        return party.host.net.queue.stream().anyMatch(row -> row.to().equals(party.b.id())
                &&action.equals(body(row.message()).getString("action")));
    }
}
