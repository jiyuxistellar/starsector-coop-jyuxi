package coop.compat;

import com.fs.starfarer.api.ModManagerAPI;
import coop.config.CoopNexVersions;
import coop.util.CoopLog;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/** Application bootstrap and synchronous bridge for an optional, reviewed Nex voter. */
public final class CoopNativeAllianceVoteHook {
    private static final String PACKAGE = "exerelin.campaign.alliances.";
    private static final String VOTER = PACKAGE + "AllianceVoter";
    private static final ThreadLocal<BallotScope> ACTIVE_BALLOTS = new ThreadLocal<>();
    private static volatile RuntimeVote runtime;
    private static volatile Gate gate;

    private CoopNativeAllianceVoteHook() {}

    @FunctionalInterface
    public interface Gate {
        boolean offer(String source, String target, boolean war);
    }

    public static void install(ModManagerAPI mods) {
        var status = CoopNexerelinCompat.inspect(mods);
        if (!status.enabled() || !status.dependenciesPresent()
                || !"0.12.2d".equals(CoopNexVersions.identity(status.nexerelin().version()))) return;
        try {
            install(CoopNexerelinCompat.scriptClassLoader());
        } catch (ReflectiveOperationException | IOException | NoSuchAlgorithmException | RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopNativeAllianceVoteHook.class, "Nex automatic alliance ballot integration unavailable", failure);
        }
    }

    static synchronized void install(ClassLoader loader)
            throws ReflectiveOperationException, IOException, NoSuchAlgorithmException {
        if (runtime != null) return;
        var anchor = Class.forName(PACKAGE + "Alliance", false, loader);
        byte[] patched;
        try (var source = anchor.getClassLoader().getResourceAsStream(VOTER.replace('.', '/') + ".class")) {
            if (source == null) throw new IOException("Could not read the Nex alliance voter");
            patched = NexVoteClassPatch.patch(source.readAllBytes());
        }
        var lookup = MethodHandles.privateLookupIn(anchor, MethodHandles.lookup());
        var vote = Class.forName(VOTER + "$Vote", false, loader);
        var result = Class.forName(VOTER + "$VoteResult", false, loader);
        var patchedClass = lookup.defineClass(patched);
        var commit = MethodHandles.publicLookup().findStatic(patchedClass, "allianceVote", MethodType.methodType(void.class,
                String.class, String.class, boolean.class, result, result));
        runtime = new RuntimeVote(commit, MethodHandles.publicLookup().findStatic(vote, "valueOf",
                MethodType.methodType(vote, String.class)));
    }

    public static boolean available() { return runtime != null; }

    public static void attach(Gate owner) { if (available()) gate = owner; }

    public static void detach(Gate owner) { if (gate == owner) gate = null; }

    /** Entry from the native automatic tail, after faction normalization and the optional host prompt check. */
    public static void dispatch(String source, String target, boolean war) {
        var listener = gate;
        if (listener != null && listener.offer(source, target, war)) return;
        commit(source, target, war, Map.of());
    }

    /** Entry from the stock ballot loop. A vote only applies to the exact native motion being committed. */
    public static Object ballot(String faction, String friend, String rival, boolean war) {
        var scope = ACTIVE_BALLOTS.get();
        if (scope == null || scope.war != war) return null;
        boolean same = scope.source.equals(friend) && scope.target.equals(rival);
        boolean reverse = scope.target.equals(friend) && scope.source.equals(rival);
        return same || reverse ? scope.ballots.get(faction) : null;
    }

    public static void commit(String source, String target, boolean war, Map<String, String> choices) {
        var vote = runtime;
        if (vote == null) throw new IllegalStateException("Native alliance vote integration is unavailable");
        var old = ACTIVE_BALLOTS.get();
        try {
            var selections = new java.util.HashMap<String, Object>();
            for (var entry : choices.entrySet()) selections.put(entry.getKey(), vote.valueOf.invoke(entry.getValue()));
            ACTIVE_BALLOTS.set(new BallotScope(source, target, war, Map.copyOf(selections)));
            vote.commit.invoke(source, target, war, null, null);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Native alliance vote could not commit", failure);
        } finally {
            if (old == null) ACTIVE_BALLOTS.remove();
            else ACTIVE_BALLOTS.set(old);
        }
    }

    private record RuntimeVote(MethodHandle commit, MethodHandle valueOf) {}

    private record BallotScope(String source, String target, boolean war, Map<String, Object> ballots) {}
}
