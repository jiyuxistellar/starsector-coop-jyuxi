package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Local campaign guard for native contacts between returned members of one committed PvE scene. */
final class CoopPostBattleOverlapGuard {
    static final long MAX_WINDOW_MILLIS = 30_000L;
    private static final float MINIMUM_CLEAR_DISTANCE = 250f;
    private static final float SEPARATION_MARGIN = 100f;

    private final Map<String, Long> peers = new LinkedHashMap<>();
    private String session = "";
    private String localPlayer = "";
    private String lastRound = "";

    void returned(String currentSession, String round, String local, Set<String> roster, long now) {
        if (currentSession == null || currentSession.isBlank() || round == null || round.isBlank()
                || local == null || !roster.contains(local) || roster.size() < 2 || roster.size() > 4)
            return;
        if (!matches(currentSession, local)) {
            clear();
            session = currentSession;
            localPlayer = local;
        }
        if (round.equals(lastRound)) return;
        lastRound = round;
        long expiresAt = now <= Long.MAX_VALUE - MAX_WINDOW_MILLIS ? now + MAX_WINDOW_MILLIS : Long.MAX_VALUE;
        // A player may enter a second battle while the first window still covers another pair.
        // The current room has at most three remote players, so retain at most three live rows.
        expire(now);
        for (String remote : roster.stream().filter(id -> !local.equals(id)).sorted().toList()) {
            peers.remove(remote);
            peers.put(remote, expiresAt);
        }
        while (peers.size() > 3) peers.remove(peers.keySet().iterator().next());
    }

    void advance(String currentSession, String local, CampaignFleetAPI player,
                 Function<String, CampaignFleetAPI> lookup, long now) {
        if (!matches(currentSession, local)) {
            clear();
            return;
        }
        expire(now);
        if (player == null) return;
        peers.keySet().removeIf(peer -> {
            CampaignFleetAPI remote = lookup.apply(peer);
            return remote != null && separated(player, remote);
        });
    }

    boolean blocks(String currentSession, String local, CampaignFleetAPI player, CampaignFleetAPI target,
                   Function<String, CampaignFleetAPI> lookup, long now) {
        if (player == null || target == null || target == player) return false;
        advance(currentSession, local, player, lookup, now);
        for (String peer : peers.keySet()) {
            if (lookup.apply(peer) == target && overlapping(player, target)) return true;
        }
        return false;
    }

    private boolean matches(String currentSession, String local) {
        return Objects.equals(session, currentSession) && Objects.equals(localPlayer, local);
    }

    private void expire(long now) {
        peers.values().removeIf(expiresAt -> now >= expiresAt);
    }

    private static boolean separated(CampaignFleetAPI player, CampaignFleetAPI remote) {
        var first = player.getContainingLocation();
        var second = remote.getContainingLocation();
        if (first == null || second == null) return false;
        return first != second || distanceRelation(player, remote) > 0;
    }

    private static boolean overlapping(CampaignFleetAPI player, CampaignFleetAPI remote) {
        var location = player.getContainingLocation();
        return location != null && location == remote.getContainingLocation()
                && distanceRelation(player, remote) < 0;
    }

    private static int distanceRelation(CampaignFleetAPI player, CampaignFleetAPI remote) {
        var first = player.getLocation();
        var second = remote.getLocation();
        if (first == null || second == null) return 0;
        double dx = (double) first.x - second.x;
        double dy = (double) first.y - second.y;
        double range = Math.max(MINIMUM_CLEAR_DISTANCE,
                (double) player.getRadius() + remote.getRadius() + SEPARATION_MARGIN);
        double distanceSquared = dx * dx + dy * dy;
        if (!Double.isFinite(distanceSquared) || !Double.isFinite(range)) return 0;
        return distanceSquared <= range * range ? -1 : 1;
    }

    boolean hasPairs() { return !peers.isEmpty(); }

    void clear() {
        peers.clear();
        session = localPlayer = lastRound = "";
    }
}
