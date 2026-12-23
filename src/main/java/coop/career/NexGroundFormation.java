package coop.career;

/** Personnel and equipment are conserved even when damage has left their ratios unequal. */
public final class NexGroundFormation {
    static final String SPLIT = "SPLIT";
    static final String MERGE = "MERGE";
    static final String REBALANCE = "REBALANCE";
    static final String TRANSFER = "TRANSFER.";

    private NexGroundFormation() { }

    public record Stock(int marines, int weapons) {
        Stock plus(Stock other) {
            return new Stock(Math.addExact(marines, other.marines), Math.addExact(weapons, other.weapons));
        }
        Stock minus(Stock other) { return new Stock(marines - other.marines, weapons - other.weapons); }
        Stock half() { return new Stock(marines / 2, weapons / 2); }
        boolean valid() { return marines >= 0 && weapons >= 0 && marines <= 100000 && weapons <= 100000; }
        int size(int crew, int arms) { return arms > 0 ? weapons / arms : marines / crew; }
        boolean fits(int min, int max, int crew, int arms) {
            int size = size(crew, arms);
            return valid() && marines > 0 && size >= min && size <= max;
        }
    }

    public record Layout(Stock first, Stock second) { }

    static Layout plan(String action, Stock first, Stock second, int min, int max, int crew, int arms) {
        if (first == null || !first.valid() || min <= 0 || max < min || crew <= 0 || arms < 0) return null;
        if (SPLIT.equals(action)) {
            var half = first.half();
            var remainder = first.minus(half);
            return half.fits(min, max, crew, arms) && remainder.fits(min, max, crew, arms) ? new Layout(half, remainder) : null;
        }
        if (second == null || !second.valid()) return null;
        if (action.startsWith(TRANSFER)) {
            int count = Integer.parseInt(action.substring(TRANSFER.length()));
            if (count < 1 || count > max) return null;
            var moved = new Stock(Math.multiplyExact(count, crew), Math.multiplyExact(count, arms));
            var remaining = first.minus(moved);
            var receiving = second.plus(moved);
            return remaining.fits(min, max, crew, arms) && receiving.fits(min, max, crew, arms)
                    ? new Layout(remaining, receiving) : null;
        }
        var total = first.plus(second);
        if (MERGE.equals(action)) return total.fits(min, max, crew, arms) ? new Layout(total, null) : null;
        if (!REBALANCE.equals(action)) return null;
        var half = total.half();
        var remainder = total.minus(half);
        return !half.equals(first) && half.fits(min, max, crew, arms) && remainder.fits(min, max, crew, arms)
                ? new Layout(half, remainder) : null;
    }

    static Stock revisedLimit(Stock initial, Stock deployed, Stock moved) {
        var losses = initial.minus(deployed);
        if (!losses.valid()) throw new IllegalArgumentException("Existing unit exceeds its funded inventory");
        return moved.plus(losses);
    }
}
