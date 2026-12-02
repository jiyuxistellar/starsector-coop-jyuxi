package coop.interaction;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopInteractionTargetCacheTest {
    private static SectorEntityToken market(String id) {
        var primary = new SectorEntityToken[1];
        var market = api(MarketAPI.class, (n, a) -> n.equals("getId") ? id
                : n.equals("getPrimaryEntity") ? primary[0] : null);
        primary[0] = api(SectorEntityToken.class, (n, a) -> n.equals("getId") ? id
                : n.equals("getMarket") ? market : null);
        return primary[0];
    }

    @Test void aMissingEntityIsRetriedAfterABoundedDelayAndOnClockRollback() {
        var calls = new AtomicInteger();
        var entity = new AtomicReference<SectorEntityToken>();
        var sector = api(SectorAPI.class, (n, a) -> {
            if (!n.equals("getEntityById")) return null;
            calls.incrementAndGet(); return entity.get();
        });
        var cache = new CoopInteractionTargetCache();
        assertNull(cache.marketEntity(sector, "new-market", 1000, false));
        entity.set(market("new-market"));
        assertNull(cache.marketEntity(sector, "new-market", 1249, false));
        assertSame(entity.get(), cache.marketEntity(sector, "new-market", 1250, false));
        assertEquals(2, calls.get());
        entity.set(null);
        assertNull(cache.marketEntity(sector, "new-market", 2000, false));
        entity.set(market("new-market"));
        assertSame(entity.get(), cache.marketEntity(sector, "new-market", 1999, false));
    }

    @Test void anOpenMarketOverridesAnEarlierMissImmediately() {
        var calls = new AtomicInteger();
        var dialog = new AtomicReference<InteractionDialogAPI>();
        var ui = api(CampaignUIAPI.class, (n, a) -> n.equals("getCurrentInteractionDialog") ? dialog.get() : null);
        var sector = api(SectorAPI.class, (n, a) -> {
            if (n.equals("getCampaignUI")) return ui;
            if (n.equals("getEntityById")) calls.incrementAndGet();
            return null;
        });
        var cache = new CoopInteractionTargetCache();
        assertNull(cache.marketEntity(sector, "new-market", 1000, false));
        var target = market("new-market");
        dialog.set(api(InteractionDialogAPI.class, (n, a) -> n.equals("getInteractionTarget") ? target : null));
        assertSame(target, cache.marketEntity(sector, "new-market", 1001, false));
        assertEquals(1, calls.get());
    }

    @Test void positiveMarketsAreNeverRetainedAcrossDespawnOrReplacement() {
        var entity = new AtomicReference<>(market("market"));
        var sector = api(SectorAPI.class, (n, a) -> n.equals("getEntityById") ? entity.get() : null);
        var cache = new CoopInteractionTargetCache();
        assertSame(entity.get(), cache.marketEntity(sector, "market", 1000, false));
        var replacement = market("market"); entity.set(replacement);
        assertSame(replacement, cache.marketEntity(sector, "market", 1001, false));
        entity.set(null);
        assertNull(cache.marketEntity(sector, "market", 1002, false));
    }

    @Test void releasedClaimsSectorReplacementAndSessionClearDropMisses() {
        var entity = market("market");
        var calls = new AtomicInteger();
        var current = new AtomicReference<SectorEntityToken>();
        var sector = api(SectorAPI.class, (n, a) -> {
            if (!n.equals("getEntityById")) return null;
            calls.incrementAndGet(); return current.get();
        });
        var cache = new CoopInteractionTargetCache();
        cache.marketEntity(sector, "market", 1000, false);
        cache.retainClaims(sector, List.of()); current.set(entity);
        assertSame(entity, cache.marketEntity(sector, "market", 1001, false));
        current.set(null); cache.marketEntity(sector, "market", 1002, false);
        var replacementSector = api(SectorAPI.class, (n, a) -> n.equals("getEntityById") ? entity : null);
        assertSame(entity, cache.marketEntity(replacementSector, "market", 1003, false));
        cache.marketEntity(sector, "market", 1004, false); current.set(entity); cache.clear();
        assertSame(entity, cache.marketEntity(sector, "market", 1005, false));
        assertEquals(5, calls.get());
    }

    @Test void currentKnownFleetMembershipDoesNotPinAnIdAfterTheMirrorLeaves() {
        var entity = market("reused-id");
        var calls = new AtomicInteger();
        var sector = api(SectorAPI.class, (n, a) -> {
            if (!n.equals("getEntityById")) return null;
            calls.incrementAndGet(); return entity;
        });
        var cache = new CoopInteractionTargetCache();
        assertNull(cache.marketEntity(sector, "reused-id", 1000, true));
        assertEquals(0, calls.get());
        assertSame(entity, cache.marketEntity(sector, "reused-id", 1001, false));
    }

    @Test void adversarialClaimChurnCannotRetainUnboundedMisses() {
        var calls = new AtomicInteger();
        var sector = api(SectorAPI.class, (n, a) -> {
            if (n.equals("getEntityById")) calls.incrementAndGet(); return null;
        });
        var cache = new CoopInteractionTargetCache();
        for (int i = 0; i < 65; i++) cache.marketEntity(sector, "id-" + i, 1000, false);
        cache.marketEntity(sector, "id-0", 1001, false);
        assertEquals(66, calls.get(), "oldest miss is evicted at the bound");
        cache.retainClaims(sector, List.of(new CoopInteractionClaim("id-0", "H", "claim", 1)));
        cache.marketEntity(sector, "id-0", 1002, false);
        cache.marketEntity(sector, "id-64", 1002, false);
        assertEquals(67, calls.get(), "only still-active claim misses remain");
    }
}
