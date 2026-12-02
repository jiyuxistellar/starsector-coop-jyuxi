package coop.compat;

import java.util.List;

/** Shared immutable fixtures for tests that exercise the read-only Nexerelin operation page. */
public final class CoopNexerelinOperationFixtures {
    private CoopNexerelinOperationFixtures() { }

    public static CoopNexerelinOperationSnapshot sample(long tick) {
        return new CoopNexerelinOperationSnapshot(tick, List.of(
                operation("NEXOP-0000000000000002", CoopNexerelinOperationSnapshot.Kind.RAID,
                        CoopNexerelinOperationSnapshot.Status.ENDING),
                operation("NEXOP-0000000000000001", CoopNexerelinOperationSnapshot.Kind.INVASION,
                        CoopNexerelinOperationSnapshot.Status.ACTIVE),
                operation("NEXOP-0000000000000003", CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET,
                        CoopNexerelinOperationSnapshot.Status.ACTIVE)));
    }

    private static CoopNexerelinOperationSnapshot.Operation operation(String id,
            CoopNexerelinOperationSnapshot.Kind kind, CoopNexerelinOperationSnapshot.Status status) {
        String type = switch (kind) {
            case INVASION -> "INVASION";
            case RAID -> "RAID";
            case OFFENSIVE_FLEET -> "OFFENSIVE_FLEET";
        };
        String name = switch (kind) {
            case INVASION -> "围攻星港";
            case RAID -> "边境袭击";
            case OFFENSIVE_FLEET -> "敌对舰队行动";
        };
        return new CoopNexerelinOperationSnapshot.Operation(id, kind, type, name,
                "hegemony", "独立势力", "source-market", "核心世界", "target-market", "边境殖民地",
                status, status == CoopNexerelinOperationSnapshot.Status.ENDED ? "SUCCESS" : "",
                3, 12.5f, kind == CoopNexerelinOperationSnapshot.Kind.RAID
                        || kind == CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET ? 140f : null);
    }
}
