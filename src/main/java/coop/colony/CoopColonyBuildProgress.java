package coop.colony;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import coop.campaign.CoopDelimited;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.StringJoiner;

/** Copies the native timer used by the industry panel for the current build or upgrade. */
public final class CoopColonyBuildProgress {
    private static final VarHandle BUILD_TIME = buildTime();

    private CoopColonyBuildProgress() {}

    private static VarHandle buildTime() {
        try {
            return MethodHandles.privateLookupIn(BaseIndustry.class, MethodHandles.lookup())
                    .findVarHandle(BaseIndustry.class, "buildTime", float.class);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    public static String capture(MarketAPI market) {
        return CoopColonyManagement.isManaged(market) ? captureMarket(market) : "";
    }

    public static String captureMarket(MarketAPI market) {
        if (market == null || market.getPrimaryEntity() == null || market.getIndustries() == null) return "";
        var rows = new StringJoiner("\n");
        for (var candidate : market.getIndustries()) {
            if (!(candidate instanceof BaseIndustry industry)) continue;
            var phase = CoopColonyManagement.liveBuildState(industry);
            if (phase == CoopColonyManagement.BuildState.NONE) continue;
            float elapsed = industry.getBuildProgress();
            float duration = (float) BUILD_TIME.get(industry);
            if (!valid(elapsed, duration)) continue;
            rows.add(CoopDelimited.field(industry.getId()) + "|" + phase.name() + "|"
                    + CoopDelimited.field(CoopColonyManagement.specUpgradeId(industry)) + "|" + elapsed + "|" + duration);
        }
        if (rows.length() == 0) return "";
        return CoopDelimited.field(market.getPrimaryEntity().getId()) + "|" + CoopDelimited.field(market.getFactionId())
                + "\n" + rows;
    }

    public static void apply(String marketId, String progress) {
        var market = CoopColonyManagement.resolveMarket(marketId);
        if (!CoopColonyManagement.isManaged(market) || market.getPrimaryEntity() == null) return;
        apply(market, progress);
    }

    public static void applyMarket(MarketAPI market,String progress) {
        if (market != null && market.isInEconomy() && market.getPrimaryEntity() != null) apply(market,progress);
    }

    static void apply(MarketAPI market, String progress) {
        var rows = progress.split("\n", -1);
        var scope = CoopDelimited.split(rows[0]);
        if (scope.size() != 2 || !scope.get(0).equals(market.getPrimaryEntity().getId())
                || !scope.get(1).equals(market.getFactionId())) return;
        for (int index = 1; index < rows.length; index++) {
            var record = CoopDelimited.split(rows[index]);
            if (record.size() != 5 || !(market.getIndustry(record.get(0)) instanceof BaseIndustry industry)) continue;
            var phase = CoopColonyManagement.liveBuildState(industry);
            if (phase == CoopColonyManagement.BuildState.NONE || !phase.name().equals(record.get(1))
                    || !CoopColonyManagement.specUpgradeId(industry).equals(record.get(2))) continue;
            float elapsed = Float.parseFloat(record.get(3));
            float duration = Float.parseFloat(record.get(4));
            if (!valid(elapsed, duration)) continue;
            BUILD_TIME.set(industry, duration);
            industry.setBuildProgress(elapsed);
        }
    }

    private static boolean valid(float elapsed, float duration) {
        return Float.isFinite(elapsed) && Float.isFinite(duration) && elapsed >= 0f && elapsed < duration;
    }
}
