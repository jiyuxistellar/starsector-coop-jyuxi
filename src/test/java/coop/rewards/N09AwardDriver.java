package coop.rewards;

import coop.combat.CoopAllyBattleOutcome;
import coop.net.MissionTcpRoom312.End;
import java.util.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;

public final class N09AwardDriver {
    public static com.fs.starfarer.api.fleet.FleetMemberAPI model(){return ship();}
    public static String offer(CoopSharedRewardService service, End host, End winner) {
        var contents = new ArrayList<>(List.of(stack("supplies", 2f)));
        service.captureCargo(loot(contents), ()->{}, Set.of(host.id(),winner.id()));
        var pool = service.pendingPools().get(0).id();
        service.submitChoice(pool, Set.of());
        return pool;
    }

    public static void accept(CoopSharedRewardService service) {
        var screen = new CoopD11BUPassDialogTest.Ui(com.fs.starfarer.api.Global.getSector());
        screen.use();
        service.tick();
        screen.click("close");
    }

    public static boolean received(String raw,String actor) {
        var pool=new CoopRewardJson.ObjectValue(raw);
        return pool.getBoolean("resolved") && CoopRewardCampaignLedger.strings(pool.getJSONArray("acks")).contains(actor);
    }

    public static Runnable damage(CoopSharedRewardService service, End host, End owner, String round,String member) throws Exception {
        var field = CoopSharedRewardService.class.getDeclaredField("lossDelivery");
        field.setAccessible(true);
        var delivery = (CoopRewardLossDelivery)field.get(service);
        var binding = new CoopEncounterRecovery(host.session).bind(Coop274RecoverySettlementTest.battle(),
                round,Set.of(host.id(),owner.id()),"",false);
        delivery.queue(binding,new CoopAllyBattleOutcome(owner.id(), List.of(), List.of(new CoopAllyBattleOutcome.Survivor(member,.25f,.15f))));
        return delivery::tick;
    }
}
