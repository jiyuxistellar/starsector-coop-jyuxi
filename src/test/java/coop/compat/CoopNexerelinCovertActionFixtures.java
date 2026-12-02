package coop.compat;

import java.util.List;

public final class CoopNexerelinCovertActionFixtures {
    private CoopNexerelinCovertActionFixtures() { }

    public static CoopNexerelinCovertActionSnapshot.Action action(String id,
            CoopNexerelinCovertActionSnapshot.Lifecycle lifecycle) {
        boolean ended = lifecycle == CoopNexerelinCovertActionSnapshot.Lifecycle.ENDED;
        return new CoopNexerelinCovertActionSnapshot.Action(id, "sabotage_industry", "破坏工业",
                "秘密行动：工业破坏", "market_abc", "苍蓝港", "hegemony", "霸主国",
                "independent", "独立势力", "", "", lifecycle,
                ended ? "SUCCESS" : "IN_PROGRESS", ended ? "SUCCESS_DETECTED" : "",
                3, 25000, 4.5f, ended ? 0f : 1.25f, true);
    }

    public static CoopNexerelinCovertActionSnapshot sample(long tick) {
        return new CoopNexerelinCovertActionSnapshot(tick, List.of(
                action("NEXCOV-0000000000000002", CoopNexerelinCovertActionSnapshot.Lifecycle.ENDED),
                action("NEXCOV-0000000000000001", CoopNexerelinCovertActionSnapshot.Lifecycle.ACTIVE)));
    }
}
