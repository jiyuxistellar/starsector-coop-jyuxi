package coop.campaign;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import java.util.Map;

/** Native quantity operations shared by snapshot replacement and signed market transactions.
 * Ship identity/reconstruction and hireable people belong to their separate engine structures.
 */
final class CoopMarketCargoItems {
    @FunctionalInterface
    private interface QuantityChange { void apply(CargoAPI cargo, String id, int quantity); }
    private record Operations(QuantityChange add, QuantityChange remove) { }
    private static final Map<CoopMarketSync.ItemKind, Operations> TYPES = Map.of(
            CoopMarketSync.ItemKind.COMMODITY, new Operations(CargoAPI::addCommodity, CargoAPI::removeCommodity),
            CoopMarketSync.ItemKind.WEAPON, new Operations(CargoAPI::addWeapons, CargoAPI::removeWeapons),
            CoopMarketSync.ItemKind.FIGHTER, new Operations(CargoAPI::addFighters, CargoAPI::removeFighters),
            CoopMarketSync.ItemKind.SPECIAL, new Operations(CoopMarketCargoItems::addSpecial, CoopMarketCargoItems::removeSpecial));

    private CoopMarketCargoItems() { }

    static void add(CargoAPI cargo, CoopMarketSync.ItemKind kind, String id, int quantity) {
        change(cargo, kind, id, quantity, false);
    }

    static void remove(CargoAPI cargo, CoopMarketSync.ItemKind kind, String id, int quantity) {
        change(cargo, kind, id, quantity, true);
    }

    static void transaction(CargoAPI cargo, CoopMarketSync.ItemKind kind, String id, int quantity) {
        boolean removing = quantity > 0;
        // Keep direction separate from magnitude: zero and MIN_VALUE retain the old native call.
        change(cargo, kind, id, removing ? quantity : -quantity, removing);
    }

    private static void change(CargoAPI cargo, CoopMarketSync.ItemKind kind, String id,
                               int quantity, boolean removing) {
        Operations operations = TYPES.get(kind);
        if (operations != null) (removing ? operations.remove() : operations.add()).apply(cargo, id, quantity);
    }

    private static void addSpecial(CargoAPI cargo, String id, int quantity) {
        if (quantity > 0) cargo.addSpecial(specialData(id), quantity);
    }

    private static void removeSpecial(CargoAPI cargo, String id, int quantity) {
        if (quantity > 0) cargo.removeItems(CargoAPI.CargoItemType.SPECIAL, specialData(id), quantity);
    }

    private static SpecialItemData specialData(String id) {
        return new SpecialItemData(CoopMarketSync.specialId(id), CoopMarketSync.specialData(id));
    }
}
