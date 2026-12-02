package coop.fleet;

import java.util.Random;

/** A tracked Java Random for the transient stock ship-recovery damage generator. */
public final class CoopHullDamageRandom extends Random {
    private static final long MULTIPLIER = 0x5DEECE66DL;
    private static final long ADDEND = 0xBL;
    private static final long MASK = (1L << 48) - 1;
    private long state;
    private Double cachedGaussian;

    private CoopHullDamageRandom(long seed) {
        super(seed);
    }

    /** Follows the nonzero-seed stock Misc.getRandom path, including its final reseed. */
    public static Random forSalvage(long seed, int warmup) {
        if (seed == 0 || warmup < 0) throw new IllegalArgumentException("salvage random seed");
        var source = new Random(seed);
        for (int index = 0; index < warmup; index++) source.nextLong();
        return new CoopHullDamageRandom(source.nextLong());
    }

    static CoopHullDamageRandom restore(CoopHullCondition.DamageRandom snapshot) {
        var random = new CoopHullDamageRandom(0);
        random.state = snapshot.seed();
        random.cachedGaussian = snapshot.cachedGaussian();
        return random;
    }

    synchronized CoopHullCondition.DamageRandom snapshot() {
        return new CoopHullCondition.DamageRandom(state, cachedGaussian);
    }

    @Override
    public synchronized void setSeed(long seed) {
        state = (seed ^ MULTIPLIER) & MASK;
        cachedGaussian = null;
    }

    @Override
    protected synchronized int next(int bits) {
        state = (state * MULTIPLIER + ADDEND) & MASK;
        return (int) (state >>> (48 - bits));
    }

    @Override
    public synchronized double nextGaussian() {
        if (cachedGaussian != null) {
            double result = cachedGaussian;
            cachedGaussian = null;
            return result;
        }
        double first;
        double second;
        double length;
        do {
            first = 2 * nextDouble() - 1;
            second = 2 * nextDouble() - 1;
            length = first * first + second * second;
        } while (length >= 1 || length == 0);
        double scale = StrictMath.sqrt(-2 * StrictMath.log(length) / length);
        cachedGaussian = second * scale;
        return first * scale;
    }
}
