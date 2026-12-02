package coop.interaction;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import coop.time.CoopMarketTradePolicy;

import java.util.Collection;
import java.util.LinkedHashMap;

/**
 * Per-pump hints for classifying active interaction targets. A host fleet id need not be a native
 * entity id on a guest, and a native sector-wide miss scans every star system. Only misses are
 * retained, briefly; market objects and claim/permission decisions are always read live.
 */
public final class CoopInteractionTargetCache {
    private static final long MISS_TTL_MILLIS = 250L;
    private static final int MAX_MISSES = 64;

    private record Miss(long checkedAt, long expiresAt) {}

    private final LinkedHashMap<String, Miss> misses = new LinkedHashMap<>();
    private final java.util.Set<String> jumpPoints = new java.util.HashSet<>();
    private SectorAPI sector;

    /** Drop released claims without retaining engine objects across a sector/session change. */
    public void retainClaims(SectorAPI currentSector, Collection<CoopInteractionClaim> claims) {
        scopeTo(currentSector);
        jumpPoints.removeIf(id -> claims.stream().noneMatch(claim -> id.equals(claim.entityId())));
        var iterator = misses.keySet().iterator();
        while (iterator.hasNext()) {
            String id = iterator.next();
            boolean held = false;
            for (var claim : claims) {
                if (id.equals(claim.entityId())) {
                    held = true;
                    break;
                }
            }
            if (!held) iterator.remove();
        }
    }

    /**
     * This hint is used only by the per-frame world-input/trading classification. Actual interaction
     * admission must continue to resolve and validate its target afresh.
     */
    public SectorEntityToken marketEntity(SectorAPI currentSector, String id, long now,
                                          boolean knownNonMarket) {
        scopeTo(currentSector);
        if (currentSector == null || id == null) return null;
        if (knownNonMarket) {
            // Existing mirror membership is current, unlike a remote id looked up in the local
            // engine. Campaign fleets never qualify as ordinary markets, even station fleets.
            misses.remove(id);
            jumpPoints.remove(id);
            return null;
        }
        try {
            var ui = currentSector.getCampaignUI();
            var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
            var target = dialog == null ? null : dialog.getInteractionTarget();
            if (target != null && id.equals(CoopMarketTradePolicy.interactionEntityId(target))) {
                misses.remove(id);
                if (target instanceof JumpPointAPI) jumpPoints.add(id); else jumpPoints.remove(id);
                return CoopMarketTradePolicy.isMarket(target) ? target : null;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A missing/transitioning UI is not evidence about the world entity.
        }
        Miss miss = misses.get(id);
        if (miss != null && now >= miss.checkedAt() && now < miss.expiresAt()) return null;
        SectorEntityToken entity = null;
        try { if (!id.startsWith("coop:market:")) entity = coop.seed.CoopWorldIdentityRegistry.resolveEntity(currentSector,id); }
        catch (RuntimeException | LinkageError unavailable) { /* Classification only; unknown stays blocked. */ }
        if (entity instanceof JumpPointAPI) jumpPoints.add(id); else jumpPoints.remove(id);
        SectorEntityToken target = null;
        try {
            target = id.startsWith("coop:market:") ? CoopMarketTradePolicy.marketEntity(currentSector, id)
                    : CoopMarketTradePolicy.isMarket(entity) ? entity : null;
        } catch (RuntimeException | LinkageError unavailable) { /* Unknown remains a non-market. */ }
        if (target != null) {
            misses.remove(id);
            return target;
        }
        long expiry = now > Long.MAX_VALUE - MISS_TTL_MILLIS
                ? Long.MAX_VALUE : now + MISS_TTL_MILLIS;
        misses.put(id, new Miss(now, expiry));
        if (misses.size() > MAX_MISSES) {
            String oldest = misses.keySet().iterator().next();
            misses.remove(oldest); jumpPoints.remove(oldest);
        }
        return null;
    }

    public void clear() {
        misses.clear();
        jumpPoints.clear();
        sector = null;
    }

    /** A classification hint, never permission to execute a jump or acquire another player's claim. */
    public boolean knownJumpPoint(String id) { return jumpPoints.contains(id); }

    private void scopeTo(SectorAPI currentSector) {
        if (sector != currentSector) {
            misses.clear();
            jumpPoints.clear();
            sector = currentSector;
        }
    }
}
