package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import exerelin.campaign.intel.missions.remnant.SellAICore;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;

/** Read the two core slots and the final price rolled by this specific D contact. */
record NexCoreSale(int credits, List<String> items) {
    private static final VarHandle VARIATION = field("variation", SellAICore.Variation.class);
    private static final VarHandle PRIMARY = field("commodityId", String.class);
    private static final VarHandle BONUS = field("commodityId2", String.class);
    private static final VarHandle PRICE = field("price", int.class);

    private static VarHandle field(String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(SellAICore.class, MethodHandles.lookup()).findVarHandle(SellAICore.class, name, type);
        } catch (ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    static NexCoreSale read(Object nativeOffer) {
        if (nativeOffer == null || nativeOffer.getClass() != SellAICore.class) return null;
        var variation = (SellAICore.Variation) VARIATION.get(nativeOffer);
        if (variation == null) return null;
        String primary = (String) PRIMARY.get(nativeOffer), bonus = (String) BONUS.get(nativeOffer);
        var items = switch (variation) {
            case ALPHA -> List.of(Commodities.ALPHA_CORE);
            case BETA -> List.of(Commodities.BETA_CORE);
            case BETA_WITH_GAMMA -> List.of(Commodities.BETA_CORE, Commodities.GAMMA_CORE);
        };
        int price = (int) PRICE.get(nativeOffer);
        if (!items.get(0).equals(primary) || (items.size() == 2 ? !items.get(1).equals(bonus) : bonus != null)
                || price <= 0 || price > 100_000_000) return null;
        return new NexCoreSale(price, items);
    }

    String fingerprint() { return CareerBoard.hash(credits + "|" + String.join("|", items)); }

    Map<String,Integer> quantities() {
        return items.size() == 1 ? Map.of(items.get(0),1) : Map.of(items.get(0),1,items.get(1),1);
    }

    String label() {
        return String.join("、", items.stream().map(i -> Global.getSettings().getCommoditySpec(i).getName()).toList())
                + " · " + credits + " 信用点";
    }
}
