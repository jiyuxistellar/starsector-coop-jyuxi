package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.colony.CoopRaidOutcomeSync;
import coop.handshake.CoopChecksum;
import coop.seed.CoopSeedSync;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Saved hostile-act acknowledgements and outgoing results for the same campaign and player. */
final class CoopRaidReceipts {
    private final Map<String, String> committed;
    private final Map<String, String> pending;

    private CoopRaidReceipts(Map<String, String> committed, Map<String, String> pending) {
        this.committed = committed;
        this.pending = pending;
    }

    static CoopRaidReceipts open(SectorAPI sector, String player) {
        if (sector == null || player == null || player.isBlank()) return null;
        var save = sector.getPersistentData();
        if (save == null || !(save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String campaign) || campaign.isBlank()) return null;
        String scope = "coop.raidReceipts." + CoopChecksum.sha256Text(campaign + "\n" + player);
        return new CoopRaidReceipts(table(save, scope + ".committed"), table(save, scope + ".pending"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> table(Map<String, Object> save, String key) {
        return (Map<String, String>) save.computeIfAbsent(key, ignored -> new LinkedHashMap<String, String>());
    }

    static boolean tracks(CoopRaidOutcomeSync.Outcome outcome) {
        String prefix = outcome.actingPlayerId() + ":";
        return !outcome.actingPlayerId().isBlank() && outcome.outcomeId().startsWith(prefix)
                && outcome.outcomeId().substring(prefix.length()).matches("[a-f0-9-]{36}");
    }

    boolean contains(CoopRaidOutcomeSync.Outcome outcome) { return committed.containsKey(outcome.outcomeId()); }

    boolean matches(CoopRaidOutcomeSync.Outcome outcome) {
        return CoopChecksum.sha256Text(outcome.encode()).equals(committed.get(outcome.outcomeId()));
    }

    void record(CoopRaidOutcomeSync.Outcome outcome) {
        committed.put(outcome.outcomeId(), CoopChecksum.sha256Text(outcome.encode()));
    }

    void queue(CoopRaidOutcomeSync.Outcome outcome) { pending.put(outcome.outcomeId(), outcome.encode()); }

    void acknowledge(CoopRaidOutcomeSync.Outcome outcome) {
        if (outcome.encode().equals(pending.get(outcome.outcomeId()))) pending.remove(outcome.outcomeId());
    }

    List<String> awaitingAcknowledgement() { return List.copyOf(pending.values()); }
}
