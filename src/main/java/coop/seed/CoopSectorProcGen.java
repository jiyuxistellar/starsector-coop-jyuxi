package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorGenProgress;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.impl.campaign.procgen.SectorProcGen;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.util.Misc;
import coop.rng.CoopRandom;
import coop.net.CoopNetStartupConfig;
import coop.util.CoopLog;

import java.util.Random;
import java.util.function.Consumer;

public class CoopSectorProcGen extends SectorProcGen {

    /**
     * The shared engine RNG is normally rebound at application load, but other scripts may consume
     * it before the player starts a new game. Reinstall the seed-derived stream at the procgen
     * boundary so that unrelated menu/startup RNG consumption cannot shift generated system IDs.
     * Package-private sink allows the boundary behaviour to be tested without initializing the
     * engine's Global/Misc singletons in a unit test.
     */
    static Consumer<Random> miscRandomSink = random -> Misc.random = random;
    /** The vanilla sector generator uses this RNG for star-system placement and generation. */
    static Consumer<Random> starSystemRandomSink = random -> StarSystemGenerator.random = random;

    @Override
    public void prepare(CharacterCreationData data) {
        logInvocation("prepare", data);
        applyCoopSeedIfPresent(data);
        reseedProcgenRandom("prepare");
        super.prepare(data);
    }

    @Override
    public void generate(CharacterCreationData data, SectorGenProgress progress) {
        logInvocation("generate", data);
        applyCoopSeedIfPresent(data);
        // Do this immediately before the engine generates the actual sector. The earlier
        // application-load rebind is not sufficient: startup scripts and menu activity share
        // Misc.random and can advance it by a different number of draws on the two clients.
        reseedProcgenRandom("generate");
        if(Boolean.getBoolean("coop.cutAudit"))coop.career.DebrisTransmitter.observe(Global.getSector(),"BEFORE_PROCGEN");
        super.generate(data, progress);
        if(Boolean.getBoolean("coop.cutAudit"))coop.career.DebrisTransmitter.observe(Global.getSector(),"AFTER_PROCGEN");
        forceCoopSeedOntoSector();
    }

    static void reseedProcgenRandom(String stage) {
        if (!CoopRandom.isCoopSession()) {
            return;
        }
        String seedString = CoopRandom.sessionSeedString();
        // Reset each stream independently. A failure to replace Misc.random must not prevent the
        // vanilla SectorProcGen stream, StarSystemGenerator.random, from being reseeded (or vice
        // versa). The seed-lock fingerprint remains the final guard if either reset still fails.
        Throwable miscFailure = null;
        Throwable starSystemFailure = null;
        try {
            miscRandomSink.accept(CoopRandom.ofOrDefault("Misc.random"));
        } catch (RuntimeException | LinkageError ex) {
            miscFailure = ex;
        }
        try {
            starSystemRandomSink.accept(CoopRandom.ofOrDefault("StarSystemGenerator.random"));
        } catch (RuntimeException | LinkageError ex) {
            starSystemFailure = ex;
        }

        String miscStatus = miscFailure == null ? "seeded" : "failed";
        String starSystemStatus = starSystemFailure == null ? "seeded" : "failed";
        // These probes are generated from fresh topic streams and do not consume either installed
        // engine RNG. They let two real-client logs prove that both clients derived the same RNG
        // inputs at both procgen boundaries, which the old generic "seeded" status could not show.
        String miscProbe = randomProbe("Misc.random");
        String starSystemProbe = randomProbe("StarSystemGenerator.random");
        if (miscFailure == null && starSystemFailure == null) {
            CoopLog.info(CoopSectorProcGen.class,
                    "Coop reset shared RNGs at sector procgen boundary"
                            + " stage=" + stage + " seedString=" + seedString
                            + " miscRandom=seeded miscRngProbe=" + miscProbe
                            + " starSystemRandom=seeded starSystemRngProbe=" + starSystemProbe);
            return;
        }

        Throwable cause = miscFailure != null ? miscFailure : starSystemFailure;
        if (miscFailure != null && starSystemFailure != null && starSystemFailure != miscFailure) {
            cause.addSuppressed(starSystemFailure);
        }
        CoopLog.warn(CoopSectorProcGen.class,
                "Could not reset shared RNGs at sector procgen boundary"
                        + " stage=" + stage
                        + " miscRandom=" + miscStatus + " miscRngProbe=" + miscProbe
                        + " starSystemRandom=" + starSystemStatus + " starSystemRngProbe=" + starSystemProbe
                        + "; sector generation may still diverge", cause);
    }

    private static String randomProbe(String topic) {
        try {
            Random probe = CoopRandom.ofOrDefault(topic);
            return String.format("%016x-%016x", probe.nextLong(), probe.nextLong());
        } catch (RuntimeException | LinkageError ex) {
            return "unavailable";
        }
    }

    private static void forceCoopSeedOntoSector() {
        String seedString = CoopNetStartupConfig.newGameSeedFromSystemProperties();
        if (seedString.isEmpty()) {
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            String previous = sector.getSeedString();
            sector.setSeedString(seedString);
            CoopLog.info(CoopSectorProcGen.class,
                    "Coop forced sector.seedString=" + seedString
                            + " (was " + previous + ")");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopSectorProcGen.class,
                    "Failed to force coop seedString onto sector", ex);
        }
    }

    private static void logInvocation(String stage, CharacterCreationData data) {
        String incomingSeedString = data == null ? "<null>" : data.getSeedString();
        long incomingSeed = data == null ? 0L : data.getSeed();
        String configured = CoopNetStartupConfig.newGameSeedFromSystemProperties();
        CoopLog.info(CoopSectorProcGen.class,
                "CoopSectorProcGen." + stage + " invoked"
                        + " incomingSeedString=" + incomingSeedString
                        + " incomingSeedLong=" + incomingSeed
                        + " configuredCoopSeed=" + (configured.isEmpty() ? "<none>" : configured));
    }

    /**
     * Forces {@code -Dcoop.newGameSeed} onto the character-creation data, or does nothing when the
     * property is absent. Public because {@code coop.newgame.CoopNewGameDialogPlugin} pins the same
     * seed from the New Game dialog -- one derivation, two call sites, so the dialog and procgen
     * cannot disagree about what the property means.
     */
    public static void applyCoopSeedIfPresent(CharacterCreationData data) {
        applyCoopSeedIfPresent(data, true);
    }

    /**
     * As {@link #applyCoopSeedIfPresent(CharacterCreationData)}, with the log line suppressed.
     *
     * <p>{@code announce=false} is for the one caller that runs every frame: the New Game dialog
     * re-pins the panel on each {@code advance()} because the panel can write its own values back at
     * any time, and the line below is identical every time. Left unconditional it wrote roughly one
     * INFO per frame for as long as a player sat in character creation, burying the seed-lock and
     * pin lines a smoke run greps for.
     */
    public static void applyCoopSeedIfPresent(CharacterCreationData data, boolean announce) {
        if (data == null) {
            return;
        }
        String seedString = CoopNetStartupConfig.newGameSeedFromSystemProperties();
        if (seedString.isEmpty()) {
            return;
        }
        CoopSeedSync.SeedData seed = CoopSeedSync.seedDataFromSeedString(seedString);
        CoopSeedSync.applyToCharacterCreationData(data, seed);
        if (!announce) {
            return;
        }
        CoopLog.info(CoopSectorProcGen.class,
                "Coop overriding new-game seed from JVM property "
                        + CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY
                        + " seedString=" + seed.seedString()
                        + " seedLong=" + seed.seedLong());
    }
}
