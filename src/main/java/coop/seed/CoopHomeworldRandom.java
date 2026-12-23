package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.rng.CoopRandom;
import coop.util.CoopLog;
import java.util.Random;

/**
 * In D the Corvus player-homeworld pass runs after the vanilla sector has finished.
 * ExerelinProcGen.init hands its then-current StarSystemGenerator.random to
 * NexMarketBuilder before generate replaces the generator's own random.
 * Give that first consumer a room stream independent of earlier world draws.
 * Only a new game can own this scope. No market or stored ship is ever rewritten here.
 */
public final class CoopHomeworldRandom {
    private final Random previous;
    private final Random assigned;

    private CoopHomeworldRandom(Random previous) {
        this.previous=previous;
        assigned=CoopRandom.of("Nexerelin.0.12.2d.playerHomeworld");
    }

    static CoopHomeworldRandom open(Random input, String version, boolean corvus, String faction, boolean freeStart) {
        if (!CoopRandom.isCoopSession() || !"0.12.2d".equals(CoopNexVersions.identity(version))
                || !corvus || !"player".equals(faction) || freeStart) return null;
        return new CoopHomeworldRandom(input);
    }

    Random stream() { return assigned; }
    Random restore(Random current) { return current==assigned ? previous : current; }

    public static CoopHomeworldRandom begin() {
        if (!CoopRandom.isCoopSession() || Global.getSettings()==null) return null;
        var active=CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        if (!active.enabled() || !active.dependenciesPresent()
                || !"0.12.2d".equals(CoopNexVersions.identity(active.nexerelin().version()))) return null;
        return Nex.begin(active.nexerelin().version());
    }

    // Keep optional D types out of the vanilla plugin's linkage.
    private static final class Nex {
        static CoopHomeworldRandom begin(String version) {
            var config=exerelin.campaign.ExerelinSetupData.getInstance();
            var scope=open(StarSystemGenerator.random,version,
                    exerelin.campaign.SectorManager.getManager().isCorvusMode(),
                    exerelin.campaign.PlayerFactionStore.getPlayerFactionIdNGC(),config.freeStart);
            if (scope!=null) {
                StarSystemGenerator.random=scope.stream();
                CoopLog.info(CoopHomeworldRandom.class,"Coop new Nex player homeworld stream installed");
            }
            return scope;
        }
    }

    public void finish() {
        var current=StarSystemGenerator.random;
        if (current==assigned) StarSystemGenerator.random=restore(current);
        CoopLog.info(CoopHomeworldRandom.class,"Coop new Nex player homeworld stream released restored="+(current==assigned));
    }
}
