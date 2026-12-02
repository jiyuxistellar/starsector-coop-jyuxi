package coop.career;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Random;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.fs.starfarer.api.impl.campaign.econ.impl.TechMining;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import coop.util.CoopLog;

/** Stock tech-mining output reaches this hook once, before the monthly production merge. */
public final class CoopTechMining extends TechMining {
    private String investmentId;

    public static void install() {
        var settings = Global.getSettings();
        var spec = settings == null ? null : settings.getIndustrySpec(Industries.TECHMINING);
        if (spec != null && TechMining.class.getName().equals(spec.getPluginClass())) {
            spec.setPluginClass(CoopTechMining.class.getName());
        }
    }

    String investmentId() { return investmentId; }
    void bindInvestment(String id) { investmentId = id; }

    static boolean supports(Industry industry) {
        return industry != null && Industries.TECHMINING.equals(industry.getId())
                && (industry instanceof CoopTechMining || industry.getClass() == TechMining.class
                && industry.getSpec() != null && CoopTechMining.class.getName().equals(industry.getSpec().getPluginClass()));
    }

    static CoopTechMining adopt(MarketAPI market, Industry existing) {
        if (!supports(existing) || existing.getMarket() != market || market.getIndustry(existing.getId()) != existing) return null;
        if (existing instanceof CoopTechMining installed) return installed;
        var nativeIndustries = market.getIndustries();
        int index = nativeIndustries.indexOf(existing);
        if (index < 0 || nativeIndustries.get(index) != existing) return null;
        try {
            if (!(existing.getSpec().getNewPluginInstance(market) instanceof CoopTechMining installed)
                    || installed.getMarket() != market || !existing.getId().equals(installed.getId())) return null;
            NativeState.copy(existing, installed);
            nativeIndustries.set(index, installed);
            if (market.getIndustry(existing.getId()) != installed) {
                nativeIndustries.set(index, existing);
                return null;
            }
            try {
                // Stock TechMining.unapply only removes this instance's transient immigration registration.
                existing.unapply();
            } catch (RuntimeException | LinkageError failure) {
                nativeIndustries.set(index, existing);
                throw failure;
            }
            return installed;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopTechMining.class, "Could not adopt the existing stock tech mine " + market.getId(), failure);
            return null;
        }
    }

    @Override
    public String getDisruptedKey() {
        return "$core_disrupted_" + TechMining.class.getSimpleName();
    }

    @Override
    public CargoAPI generateCargoForGatheringPoint(Random random) {
        CargoAPI generated = super.generateCargoForGatheringPoint(random);
        if (generated == null || investmentId == null) return generated;
        try {
            return NativeIndustryOutputs.capture(Global.getSector(), this, generated) ? null : generated;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopTechMining.class, "Unable to reserve native tech-mining output " + investmentId, failure);
            return generated;
        }
    }

    private static final class NativeState {
        // TechMining declares only static fields in RC8. All instance state lives in BaseIndustry.
        private static final Field[] FIELDS = Arrays.stream(BaseIndustry.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers())).toArray(Field[]::new);

        static void copy(Industry from, Industry to) {
            try {
                for (var field : FIELDS) {
                    if (!field.canAccess(from)) field.setAccessible(true);
                    field.set(to, field.get(from));
                }
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException("Cannot preserve stock tech-mining state", failure);
            }
        }
    }
}
