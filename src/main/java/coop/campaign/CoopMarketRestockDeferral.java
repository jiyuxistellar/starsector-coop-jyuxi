package coop.campaign;

import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import java.util.*;

/** Keeps native restock timers off an open shelf; repays elapsed game time once on release. */
public final class CoopMarketRestockDeferral {
    private static final class Hold {
        final BaseSubmarketPlugin plugin;
        float cargo, ships;
        Hold(BaseSubmarketPlugin plugin) {
            this.plugin = plugin;
            cargo = plugin.getSinceLastCargoUpdate();
            ships = plugin.getSinceSWUpdate();
        }
        void pin() {
            cargo += Math.max(0, plugin.getSinceLastCargoUpdate());
            ships += Math.max(0, plugin.getSinceSWUpdate());
            plugin.setSinceLastCargoUpdate(0);
            plugin.setSinceSWUpdate(0);
        }
        void restore() {
            plugin.setSinceLastCargoUpdate(cargo + Math.max(0, plugin.getSinceLastCargoUpdate()));
            plugin.setSinceSWUpdate(ships + Math.max(0, plugin.getSinceSWUpdate()));
        }
    }
    private final Map<String, List<Hold>> markets = new LinkedHashMap<>();
    private boolean saving;

    /** Serialize native timer debt, rather than the temporary zeroes used by the live trade UI. */
    public void beforeSave() {
        if (saving) return;
        for (var holds : markets.values()) for (var hold : holds) {
            hold.pin();
            hold.restore();
        }
        saving = true;
    }

    /** Also called on a failed save. Time does not advance inside the engine's save callback. */
    public void afterSave() {
        if (!saving) return;
        for (var holds : markets.values()) for (var hold : holds) {
            hold.plugin.setSinceLastCargoUpdate(0);
            hold.plugin.setSinceSWUpdate(0);
        }
        saving = false;
    }

    public boolean isHeld(String marketId) { return markets.containsKey(marketId); }

    /** Advance an existing lease without resolving the market or rebuilding ignored plugin lists. */
    public boolean pinHeld(String marketId) {
        var holds = markets.get(marketId);
        if (holds == null) return false;
        if (!saving) for (var hold : holds) hold.pin();
        return true;
    }

    public void hold(String marketId, Collection<BaseSubmarketPlugin> plugins) {
        if (saving) return;
        if (pinHeld(marketId)) return;
        var holds = markets.get(marketId);
        if (holds == null) {
            holds = new ArrayList<>();
            for (var plugin : plugins) {
                var hold = new Hold(plugin);
                // Initial timers are already in Hold; do not count them a second time.
                plugin.setSinceLastCargoUpdate(0);
                plugin.setSinceSWUpdate(0);
                holds.add(hold);
            }
            markets.put(marketId, holds);
        }
    }

    public Set<String> releaseExcept(Set<String> active) {
        var released = new LinkedHashSet<String>();
        var it = markets.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (active.contains(entry.getKey())) continue;
            if (!saving) for (var hold : entry.getValue()) hold.restore();
            released.add(entry.getKey());
            it.remove();
        }
        return released;
    }
}
