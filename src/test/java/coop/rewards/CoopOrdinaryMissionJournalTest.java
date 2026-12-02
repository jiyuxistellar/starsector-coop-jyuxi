package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.rewards.CoopSharedMissionRewards.Observation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.rewards.CoopD11DMNativeMissionAccessTest.blank;
import static coop.rewards.CoopD11DMNativeMissionAccessTest.set;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopOrdinaryMissionJournalTest {
    private static final int DEPOSIT = 10000;
    private static final int REWARD = 8000;
    private static final String DELIVERY = "com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel";

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void acceptedDeliveryKeepsOriginalPayerAndOnlyNetRewardIsShared(int count) {
        var r = new CoopD11DMMissionRewardsTest.Rig(count);
        try (r) {
            var actor = r.party.a;
            var task = start(r, actor);
            assertEquals("ACCEPTED", r.hostRow().getString("nativeStatus"));
            assertEquals("HELD", r.hostRow().getString("depositState"));
            assertEquals(actor.id(), r.hostRow().getString("depositPayer"));
            assertEquals(DEPOSIT, r.hostRow().getInt("deposit"));
            assertEquals("market", r.hostRow().getString("target"));

            // Add the native escrow return locally. Finish separately models the native fee.
            r.game.get(actor).credits += DEPOSIT;
            r.finish(actor, task);
            r.assertPaid(REWARD, 0);
            assertEquals("COMPLETED", r.hostRow().getString("nativeStatus"));
            assertEquals("RETURNED", r.hostRow().getString("depositState"));
            assertEquals(0, r.game.get(actor).awards);
            assertEquals(REWARD, r.hostRow().getInt("credits"));
            r.recreate(actor);
            for (int i = 0; i < 3; i++) r.tick();
            r.assertPaid(REWARD, 0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "CANCELLED", "ABANDONED", "EXPIRED"})
    void terminalClosureIsDurableAndLostAcknowledgementIsRetried(String terminal) {
        try (var r = new CoopD11DMMissionRewardsTest.Rig(4)) {
            var actor = r.party.a;
            var task = start(r, actor);
            task.terminal = terminal;
            r.time += 5000;
            r.managers.get(actor).tick(r.time);
            var report = r.wire.remove();
            assertEquals("TASK_CLOSE", report.body().getString("action"));
            var host = r.managers.get(r.party.host);
            assertThrows(IllegalArgumentException.class, () -> host.handle("TASK_CLOSE", report.body(), r.party.b.id()));
            host.handle("TASK_CLOSE", report.body(), actor.id());
            assertEquals(terminal, r.hostRow().getString("phase"));
            assertEquals("FORFEITED", r.hostRow().getString("depositState"));
            assertEquals(actor.id(), r.hostRow().getString("depositPayer"));
            assertEquals(0, r.hostRow().getInt("credits"));
            assertEquals("market", r.hostRow().getString("target"));
            r.wire.clear(); // Lose host's TASK_CLOSED acknowledgement.

            r.recreate(actor);
            r.recreate(r.party.host);
            for (int i = 0; i < 3; i++) r.tick();
            var local = new ObjectValue(r.game.get(actor).store(CoopSharedMissionRewards.LOCAL).values().iterator().next());
            assertTrue(local.getBoolean("closedAck"));
            for (var all : r.ends) assertEquals(all == actor ? -DEPOSIT : 0, r.game.get(all).credits);
            assertTrue(r.wire.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> r.managers.get(r.party.host)
                    .handle("TASK_COMPLETE", report.body(), actor.id()));
        }
    }

    @Test
    void legacyUnboundJournalLearnsDestinationOnceAndRejectsChangedReport() {
        try (var r = new CoopD11DMMissionRewardsTest.Rig(4)) {
            var actor = r.party.a;
            var task = new Task();
            task.target = "";
            r.game.get(actor).intel.add(task);
            r.tick();
            assertEquals("", r.hostRow().getString("target"));
            task.target = "market";
            for (int i = 0; i < 3; i++) r.tick();
            assertEquals("market", r.hostRow().getString("target"));

            var report = new ObjectValue(r.hostRow().toString()).put("target", "different-market")
                    .put("nativeStatus", "EXPIRED");
            var host = r.managers.get(r.party.host);
            assertThrows(IllegalArgumentException.class, () -> host.handle("TASK_CLOSE", report, actor.id()));
            assertThrows(IllegalArgumentException.class, () -> host.handle("TASK_REGISTER", report, actor.id()));
            assertEquals("market", r.hostRow().getString("target"));
            assertEquals("REGISTERED", r.hostRow().getString("phase"));
        }
    }

    @Test
    void legacyNativeDeliveryIntelReportsFeeAndDepositSeparately() throws Exception {
        var prior = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        try {
            var event = (DeliveryBarEvent) blank(DeliveryBarEvent.class);
            set(DeliveryBarEvent.class, event, "escrow", DEPOSIT);
            set(DeliveryBarEvent.class, event, "reward", REWARD);
            var market = api(MarketAPI.class, (method, args) -> {
                if (method.equals("getId")) return "real-delivery-destination";
                if (method.equals("getName")) return "目标市场";
                if (!method.equals("getCommodityData")) return null;
                var spec = api(CommoditySpecAPI.class, (specMethod, specArgs) ->
                        specMethod.equals("getName") ? "Supplies" : null);
                return api(CommodityOnMarketAPI.class, (dataMethod, dataArgs) ->
                        dataMethod.equals("getCommodity") ? spec : null);
            });
            set(DeliveryBarEvent.class, event, "destination", market);
            var mission = (DeliveryMissionIntel) blank(DeliveryMissionIntel.class);
            set(DeliveryMissionIntel.class, mission, "event", event);
            mission.setMissionState(BaseMissionIntel.MissionState.ACCEPTED);
            var nativeEngine = new CoopSharedMissionRewards.NativeEngine();
            var accepted = nativeEngine.read(mission);
            assertEquals(DEPOSIT, accepted.deposit());
            assertEquals("ACCEPTED", accepted.nativeStatus());
            assertEquals(0, accepted.credits());
            assertEquals("real-delivery-destination", accepted.targetId());
            assertEquals("目标市场", accepted.targetName());

            mission.setDuration(60f);
            mission.setMissionState(BaseMissionIntel.MissionState.FAILED);
            mission.setMissionResult(new BaseMissionIntel.MissionResult(0, null));
            mission.setElapsedDays(59.9f);
            assertEquals("FAILED", nativeEngine.read(mission).nativeStatus());
            mission.setElapsedDays(60f);
            assertEquals("EXPIRED", nativeEngine.read(mission).nativeStatus());
            assertEquals(0, nativeEngine.read(mission).credits());

            mission.setMissionResult(new BaseMissionIntel.MissionResult(REWARD + DEPOSIT, null));
            mission.setMissionState(BaseMissionIntel.MissionState.COMPLETED);
            var completed = nativeEngine.read(mission);
            assertEquals(REWARD, completed.credits());
            assertEquals(DEPOSIT, completed.deposit());
            assertEquals("COMPLETED", completed.nativeStatus());
        } finally {
            Global.setSettings(prior);
        }
    }

    private static Task start(CoopD11DMMissionRewardsTest.Rig rig, CoopD11AHRewardAuthorityTest.End actor) {
        var task = new Task();
        rig.game.get(actor).credits -= DEPOSIT;
        rig.game.get(actor).intel.add(task);
        rig.tick();
        return task;
    }

    private static class Task extends CoopD11DMMissionRewardsTest.Task {
        String terminal = "";
        String target = "market";

        Task() {
            name = DELIVERY;
            credits = REWARD;
            xp = 0;
        }

        @Override Observation observation() {
            return new Observation(DELIVERY, "运输委托", !complete && terminal.isEmpty(),
                    complete || !terminal.isEmpty(), complete, false, REWARD, 0, complete ? REWARD : 0,
                    0, target, "交付市场", "system", "",
                    complete ? "COMPLETED" : terminal.isEmpty() ? "ACCEPTED" : terminal, DEPOSIT);
        }
    }
}
