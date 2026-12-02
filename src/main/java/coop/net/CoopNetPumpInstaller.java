package coop.net;

import com.fs.starfarer.api.campaign.SectorAPI;

import java.util.Objects;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.fs.starfarer.api.EveryFrameScript;
import coop.util.CoopLog;

public final class CoopNetPumpInstaller {
    private CoopNetPumpInstaller() {
    }

    /** @return the pump just installed, for callers that need a handle on it (the Phase 20.6 HUD). */
    public static CoopNetPump install(SectorAPI sector, CoopNetService service) {
        Objects.requireNonNull(sector, "sector");
        Objects.requireNonNull(service, "service");

        // This public replacement entry is also used outside the mod-plugin load hook. Removing
        // scripts alone does not dispose the codec workers and engine-edge callbacks they own.
        Set<CoopNetPump> outgoing = Collections.newSetFromMap(new IdentityHashMap<>());
        collectPumps(outgoing, sector.getScripts());
        collectPumps(outgoing, sector.getTransientScripts());
        for (CoopNetPump previous : outgoing) {
            try { previous.close(); }
            catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopNetPumpInstaller.class, "Coop outgoing runtime did not close cleanly", ex);
            }
        }
        sector.removeScriptsOfClass(CoopNetPump.class);
        sector.removeTransientScriptsOfClass(CoopNetPump.class);
        CoopNetPump pump = new CoopNetPump(service);
        try {
            sector.addTransientScript(pump);
            return pump;
        } catch (RuntimeException | LinkageError failedAttachment) {
            // The engine can reject a registration after it has changed its transient list.
            // Close the new runtime first so its callbacks stay inert even if removal fails.
            try {
                pump.close();
            } catch (RuntimeException | LinkageError failedClose) {
                failedAttachment.addSuppressed(failedClose);
            }
            try {
                sector.removeTransientScriptsOfClass(CoopNetPump.class);
            } catch (RuntimeException | LinkageError failedRemoval) {
                failedAttachment.addSuppressed(failedRemoval);
            }
            throw failedAttachment;
        }
    }

    private static void collectPumps(Set<CoopNetPump> outgoing, List<EveryFrameScript> scripts) {
        if (scripts == null) return;
        for (EveryFrameScript script : new ArrayList<>(scripts)) {
            if (script instanceof CoopNetPump pump) outgoing.add(pump);
        }
    }
}
