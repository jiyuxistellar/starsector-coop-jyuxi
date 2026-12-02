package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.FactionCommissionIntel;
import coop.career.PersonalCommissions;

/** Keeps the exact save-owned native commission dormant while the campaign is running as a guest. */
final class CoopNativeCommissionLifecycle {
    private static final String PAUSED = "$coopPausedNativeCommission";
    private static final String SCRIPT = "$coopPausedNativeCommissionScript";
    private static final String LISTENER = "$coopPausedNativeCommissionListener";

    private CoopNativeCommissionLifecycle() {}

    static void suspend(SectorAPI sector) {
        MemoryAPI memory = memory(sector);
        if (memory == null) return;
        var event = commission(memory);
        if (event == null || event.isEnded() || event.isEnding()) {
            clearPause(memory);
            return;
        }
        if (memory.get(PAUSED) != event) clearPause(memory);

        var scripts = sector.getScripts();
        boolean ticking = scripts != null && scripts.stream().anyMatch(script -> script == event);
        var listeners = sector.getListenerManager();
        boolean listening = listeners != null && listeners.hasListener(event);
        if (ticking || listening) {
            memory.set(PAUSED, event);
            if (ticking) {
                memory.set(SCRIPT, true);
                sector.removeScript(event);
            }
            if (listening) {
                memory.set(LISTENER, true);
                listeners.removeListener(event);
            }
        }
    }

    static void restore(SectorAPI sector) {
        MemoryAPI memory = memory(sector);
        if (memory == null) return;
        var event = commission(memory);
        if (event != null && !event.isEnded() && !event.isEnding() && memory.get(PAUSED) == event) {
            if (memory.getBoolean(SCRIPT)) {
                var scripts = sector.getScripts();
                if (scripts != null && scripts.stream().noneMatch(script -> script == event)) sector.addScript(event);
            }
            if (memory.getBoolean(LISTENER)) {
                var listeners = sector.getListenerManager();
                if (listeners != null && !listeners.hasListener(event)) listeners.addListener(event);
            }
        }
        clearPause(memory);
        if (memory.contains(PersonalCommissions.LOCAL)) {
            memory.unset(PersonalCommissions.LOCAL);
            if (event == null || event.isEnded() || event.isEnding()) memory.unset(MemFlags.FCM_FACTION);
            else memory.set(MemFlags.FCM_FACTION, event.getFaction().getId());
        }
    }

    private static MemoryAPI memory(SectorAPI sector) {
        var character = sector.getCharacterData();
        return character == null ? null : character.getMemoryWithoutUpdate();
    }

    private static FactionCommissionIntel commission(MemoryAPI memory) {
        return memory.get(MemFlags.FCM_EVENT) instanceof FactionCommissionIntel event ? event : null;
    }

    private static void clearPause(MemoryAPI memory) {
        if (memory.contains(PAUSED)) memory.unset(PAUSED);
        if (memory.contains(SCRIPT)) memory.unset(SCRIPT);
        if (memory.contains(LISTENER)) memory.unset(LISTENER);
    }
}
