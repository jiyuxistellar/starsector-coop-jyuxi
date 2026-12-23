package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import coop.fleet.CoopFleetMirror;
import coop.net.CoopNetStartupConfig;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    private final Map<String, CampaignFleetAPI> shielded = new LinkedHashMap<>();
    private String session = "";
    private String localPlayer = "";
    private final Set<String> recentRounds = new LinkedHashSet<>();

    void returned(String currentSession, String round, String local, Set<String> roster, long now) {
        if (currentSession == null || currentSession.isBlank() || round == null || round.isBlank()
                || local == null || !roster.contains(local) || roster.size() < 2
                || roster.size() > CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)
            return;
        if (!matches(currentSession, local)) {
            clear();
            session = currentSession;
            localPlayer = local;
        }
        if (!recentRounds.add(round)) return;
        if (recentRounds.size() > 256) recentRounds.remove(recentRounds.iterator().next());
        long expiresAt = now <= Long.MAX_VALUE - MAX_WINDOW_MILLIS ? now + MAX_WINDOW_MILLIS : Long.MAX_VALUE;
        // A player may enter a second battle while the first window still covers another pair.
        // The local player is not in this map; retain at most the three remote V1 guest rows.
        expire(now);
        for (String remote : roster.stream().filter(id -> !local.equals(id)).sorted().toList()) {
            peers.remove(remote);
            peers.put(remote, expiresAt);
        }
        while (peers.size() > CoopNetStartupConfig.MAX_GUESTS_V1)
            peers.remove(peers.keySet().iterator().next());
    }

    void advance(String currentSession, String local, CampaignFleetAPI player,
                 Function<String, CampaignFleetAPI> lookup, long now) {
        if (!matches(currentSession, local)) {
            clear();
            return;
        }
        expire(now);
        if (player != null) peers.keySet().removeIf(peer -> {
            CampaignFleetAPI remote = lookup.apply(peer);
            return remote != null && separated(player, remote);
        });
        shielded.entrySet().removeIf(entry -> {
            var old=entry.getValue();
            if (player!=null && peers.containsKey(entry.getKey()) && lookup.apply(entry.getKey())==old
                    && overlapping(player,old)) return false;
            CoopFleetMirror.setPostBattleOverlap(old,false);
            return true;
        });
        if (player==null) return;
        for (String peer : peers.keySet()) {
            if (shielded.containsKey(peer)) continue;
            var remote=lookup.apply(peer);
            if (remote!=null && remote!=player && overlapping(player,remote)) {
                CoopFleetMirror.setPostBattleOverlap(remote,true);
                shielded.put(peer,remote);
            }
        }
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

    boolean hasPairs() { return !peers.isEmpty() || !shielded.isEmpty(); }

    void clear() {
        for (var mirror:shielded.values()) CoopFleetMirror.setPostBattleOverlap(mirror,false);
        shielded.clear();
        peers.clear();
        session = localPlayer = "";
        recentRounds.clear();
    }
}
