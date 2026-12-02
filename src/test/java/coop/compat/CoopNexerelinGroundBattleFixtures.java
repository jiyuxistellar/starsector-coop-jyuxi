package coop.compat;

import java.util.List;

/** Cross-package, test-only fixtures for the D11-F read-only ground battle snapshot. */
public final class CoopNexerelinGroundBattleFixtures {
    private CoopNexerelinGroundBattleFixtures() { }

    public static CoopNexerelinGroundBattleSnapshot.Battle battle(String id,
            CoopNexerelinGroundBattleSnapshot.Status status) {
        return new CoopNexerelinGroundBattleSnapshot.Battle(id, "market_abc", "苍蓝港",
                "hegemony", "霸主国", "independent", "独立势力", status,
                status == CoopNexerelinGroundBattleSnapshot.Status.ENDED ? "ATTACKER_VICTORY" : "",
                4, status == CoopNexerelinGroundBattleSnapshot.Status.ACTIVE,
                5, 3, 7, 5, 22.5f, 19.0f);
    }

    public static CoopNexerelinGroundBattleSnapshot sample(long tick) {
        return new CoopNexerelinGroundBattleSnapshot(tick, List.of(
                battle("NEXGB-0000000000000002", CoopNexerelinGroundBattleSnapshot.Status.ENDED),
                battle("NEXGB-0000000000000001", CoopNexerelinGroundBattleSnapshot.Status.ACTIVE)));
    }
}
