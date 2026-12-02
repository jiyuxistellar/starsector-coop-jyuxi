package coop.rewards;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Set;

import static coop.rewards.CoopD11BKExperienceTest.body;
import static org.junit.jupiter.api.Assertions.*;

class CoopSettledAwardReceiptTest {
    private static final String ROUND = "closed-delegated-round";
    private static final String RECEIPTS = "coop.sharedRewardReceipts.v1";

    @Test
    void aDeliveredAwardCanBeAcknowledgedAfterHostServiceReloadWithoutANativeDialog() {
        try (var party = new CoopD11AHRewardAuthorityTest.Party()) {
            String pool = readyAllocation(party);
            party.b.rewards.setLossReady(id -> id.equals("shared:" + ROUND + ":" + party.b.id()));
            reloadHostAndSend(party);

            party.host.use();
            assertFalse(party.host.rewards.requestPendingPool(pool));
            party.c.use();
            assertFalse(party.c.rewards.requestPendingPool(pool));
            party.b.use();
            assertEquals(20f, party.b.world.cargoItems.get("supplies"));
            assertEquals("APPLIED", CoopRepairPoolUi280Test.receipt(party.b.world, pool + ":cargo-0"));
            assertEquals("查看分配结果", party.b.rewards.pendingPools().get(0).status());
            assertTrue(party.b.rewards.requestPendingPool(pool));

            var ui = CoopRepairPoolUi280Test.open(party.b.rewards, party.b.world);
            assertNull(ui.shown.getContext());
            assertEquals("确认结算结果", ui.options.get("close"));
            ui.click("close");
            assertNull(ui.shown);
            assertEquals("YES", CoopRepairPoolUi280Test.receipt(party.b.world, "seen:" + pool));
            party.deliver(party.b, party.host);
            assertTrue(CoopRewardCampaignLedger.strings(party.pool().getJSONArray("acks")).contains(party.b.id()));

            party.b.rewards = new CoopSharedRewardService(party.b.net, party.b.session);
            party.b.rewards.setLossReady(id -> true);
            reloadHostAndSend(party);
            party.b.use();
            assertTrue(party.b.rewards.pendingPools().isEmpty());
            assertEquals(20f, party.b.world.cargoItems.get("supplies"));
            assertTrue(party.host.world.cargoItems.isEmpty());
            assertTrue(party.c.world.cargoItems.isEmpty());
        }
    }

    @Test
    void uncertainDeliveryCannotBeAcknowledgedOrHiddenByALegacySeenReceipt() {
        try (var party = new CoopD11AHRewardAuthorityTest.Party()) {
            String pool = readyAllocation(party);
            var receipts = new LinkedHashMap<String, String>();
            receipts.put("seen:" + pool, "YES");
            receipts.put(pool + ":cargo-0", "APPLYING");
            party.b.world.saved.put(RECEIPTS, receipts);
            party.b.rewards = new CoopSharedRewardService(party.b.net, party.b.session);
            party.b.rewards.setLossReady(id -> true);
            reloadHostAndSend(party);

            party.b.use();
            assertEquals("查看到账状态", party.b.rewards.pendingPools().get(0).status());
            var ui = CoopRepairPoolUi280Test.open(party.b.rewards, party.b.world);
            assertEquals("稍后查看（1 项待到账）", ui.options.get("close"));
            assertTrue(ui.text.stream().anyMatch(text -> text.contains("到账尚未确认")));
            ui.click("close");
            assertFalse(party.b.net.queue.stream().anyMatch(wire -> body(wire.message()).getString("action").equals("ACK")));
            assertNull(receipts.get("seen:" + pool));
            assertEquals("APPLYING", receipts.get(pool + ":cargo-0"));
            assertTrue(party.b.world.cargoItems.isEmpty());
            assertTrue(party.b.rewards.requestPendingPool(pool));
        }
    }

    private static String readyAllocation(CoopD11AHRewardAuthorityTest.Party party) {
        Set<String> players = Set.of(party.a.id(), party.b.id());
        String permit = party.host.rewards.authorizeSharedBattle("spent-target", party.a.id(), players, ROUND);
        party.host.rewards.sealBattleParticipants(permit, players);
        party.host.rewards.commitBattleSettlement(permit);
        party.deliver(party.host, party.a);
        party.deliver(party.host, party.b);
        party.cargo(permit, players);
        party.deliver(party.a, party.host);
        party.deliver(party.host, party.a);
        party.deliver(party.host, party.b);
        var pool = party.pool();
        String id = pool.getString("id");
        party.a.use();
        party.a.rewards.submitChoice(id, Set.of());
        party.b.use();
        party.b.rewards.submitChoice(id, Set.of("cargo-0"));
        party.deliver(party.a, party.host);
        party.deliver(party.b, party.host);
        assertTrue(party.pool().getBoolean("resolved"));
        assertEquals(party.b.id(), party.pool().getJSONArray("awards").getJSONObject(0).getString("winner"));
        return id;
    }

    private static void reloadHostAndSend(CoopD11AHRewardAuthorityTest.Party party) {
        party.host.net.queue.clear();
        party.host.use();
        party.host.rewards = new CoopSharedRewardService(party.host.net, party.host.session);
        party.host.rewards.tick();
        party.deliver(party.host, party.a);
        party.deliver(party.host, party.b);
        party.deliver(party.host, party.c);
    }
}
