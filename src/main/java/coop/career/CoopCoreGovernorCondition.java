package coop.career;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionPlugin;
import com.fs.starfarer.api.impl.campaign.econ.AICoreAdmin;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Routes shared governor removal through the ledger while retaining the native tenure timer. */
public final class CoopCoreGovernorCondition extends AICoreAdmin {
    static final String INSTALLATION = "$coop_governor_installation";
    private static final VarHandle NATIVE_PLUGIN = nativePlugin();
    private final AICoreAdmin nativeCondition;

    private CoopCoreGovernorCondition(AICoreAdmin nativeCondition) {
        this.nativeCondition = nativeCondition;
    }

    public static boolean manages(MarketAPI market) {
        if (market == null) return false;
        var admin = market.getAdmin();
        return admin != null && admin.isAICore() && admin.getMemoryWithoutUpdate() != null
                && admin.getMemoryWithoutUpdate().getString(INSTALLATION) != null;
    }

    static boolean protect(MarketAPI market) {
        if (!market.hasCondition(Conditions.AI_CORE_ADMIN)) market.addCondition(Conditions.AI_CORE_ADMIN);
        var condition = market.getCondition(Conditions.AI_CORE_ADMIN);
        if (condition == null) return false;
        if (condition.getPlugin() instanceof CoopCoreGovernorCondition) return true;
        if (!(condition.getPlugin() instanceof AICoreAdmin stock) || NATIVE_PLUGIN == null
                || !NATIVE_PLUGIN.coordinateTypes().get(0).isInstance(condition)) return false;
        var guard = new CoopCoreGovernorCondition(stock);
        guard.init(market, condition);
        NATIVE_PLUGIN.set(condition, guard);
        return condition.getPlugin() == guard;
    }

    private static VarHandle nativePlugin() {
        try {
            var type = Class.forName("com.fs.starfarer.campaign.econ.MarketCondition");
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                    .findVarHandle(type, "plugin", MarketConditionPlugin.class);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Override public boolean canRemove() { return !manages(market) && nativeCondition.canRemove(); }
    boolean canReturnCore() { return nativeCondition.canRemove(); }
    @Override public void advance(float amount) { nativeCondition.advance(amount); }
    @Override public float getDaysActive() { return nativeCondition.getDaysActive(); }
    @Override public void setDaysActive(float days) { nativeCondition.setDaysActive(days); }
}
