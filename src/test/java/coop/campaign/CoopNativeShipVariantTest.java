package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponSize;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponType;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import com.fs.starfarer.api.loading.WeaponGroupType;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.Y;
import com.fs.starfarer.loading.specs.g;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopNativeShipVariantTest {
    private static final String WEAPON = "coop_headless_ziggurat_variant_weapon";
    private static final String STOCK = "coop_headless_native_stock_module";
    private final SettingsAPI priorSettings = Global.getSettings();
    private final Map<String, g> hulls = new HashMap<>();
    private final Map<String, HullVariantSpec> stock = new HashMap<>();

    @AfterEach void restore() throws ReflectiveOperationException {
        Global.setSettings(priorSettings);
        registry("o00O", "Ò00000").remove(WEAPON);
        registry("new", "Ó00000").remove(STOCK);
    }

    @Test void nativeClonePreservesWeaponsGroupsModsProvenanceAndOrderedStationModules() throws ReflectiveOperationException {
        settings();
        var hull = hull("ziggurat_dhull", "ziggurat");
        hull.addBuiltInMod("unstable_injector");
        hull.addWeaponSlot(slot("B", WeaponType.STATION_MODULE));
        hull.addWeaponSlot(slot("A", WeaponType.STATION_MODULE));
        hull.addWeaponSlot(slot("C", WeaponType.STATION_MODULE));
        hull.addWeaponSlot(slot("LEFT", WeaponType.ENERGY));
        hull.addWeaponSlot(slot("RIGHT", WeaponType.ENERGY));
        var moduleHull = hull("module_hull", "module_hull");
        var stockModule = new HullVariantSpec(STOCK, moduleHull);
        stockModule.setSource(VariantSource.STOCK);
        stock.put(STOCK, stockModule);
        registry("new", "Ó00000").put(STOCK, stockModule);
        registry("o00O", "Ò00000").put(WEAPON, new BaseWeaponSpec(WEAPON));

        var source = new HullVariantSpec("ziggurat_local_refit_83", hull);
        source.setSource(VariantSource.REFIT);
        source.setOriginalVariant("ziggurat_Experimental");
        source.setVariantDisplayName("实验装配 | 甲");
        source.setGoalVariant(true);
        source.setMayAutoAssignWeapons(false);
        source.addTag(Tags.SHIP_CAN_NOT_SCUTTLE);
        source.addTag(Tags.SHIP_UNIQUE_SIGNATURE);
        source.setNumFluxVents(19);
        source.setNumFluxCapacitors(5);
        source.addMod("fluxdistributor");
        source.addPermaMod("degraded_engines");
        source.addPermaMod("hardenedshieldemitter", true);
        source.addSuppressedMod("faulty_grid");
        source.getSModdedBuiltIns().add("unstable_injector");
        source.addWeapon("LEFT", WEAPON);
        source.addWeapon("RIGHT", WEAPON);
        source.setWingId(2, "talon_wing");
        source.setWingId(4, null);
        var group = new WeaponGroupSpec(WeaponGroupType.ALTERNATING);
        group.setAutofireOnByDefault(true);
        group.addSlot("RIGHT");
        group.addSlot("LEFT");
        source.addWeaponGroup(group);
        source.getWeaponGroups().add(new WeaponGroupSpec(WeaponGroupType.LINKED));

        var fittedModule = new HullVariantSpec("module_in_room_refit", moduleHull);
        fittedModule.setSource(VariantSource.REFIT);
        fittedModule.setOriginalVariant(STOCK);
        fittedModule.setNumFluxVents(8);
        fittedModule.addTag("fitted-module-tag");
        source.setModuleVariant("B", fittedModule);
        source.getStationModules().put("B", STOCK);
        source.getStationModules().put("A", STOCK);
        source.getStationModules().put("C", null);

        String proof = CoopNativeShipVariant.capture(source);
        var restored = CoopNativeShipVariant.materialize(proof, "ziggurat");
        assertInstanceOf(HullVariantSpec.class, restored);
        assertNotSame(source, restored);
        assertEquals(proof, CoopNativeShipVariant.capture(restored));
        assertEquals("ziggurat_dhull", restored.getHullSpec().getHullId());
        assertEquals("ziggurat_local_refit_83", restored.getHullVariantId());
        assertEquals("ziggurat_Experimental", restored.getOriginalVariant());
        assertEquals(Set.of("degraded_engines", "hardenedshieldemitter"), restored.getPermaMods());
        assertEquals(Set.of("hardenedshieldemitter"), restored.getSMods());
        assertEquals(Set.of("unstable_injector"), restored.getSModdedBuiltIns());
        assertEquals(Set.of("faulty_grid"), restored.getSuppressedMods());
        assertEquals(WEAPON, restored.getWeaponId("RIGHT"));
        assertEquals("talon_wing", restored.getWingId(2));
        assertEquals(source.getWings(), restored.getWings());
        assertEquals(List.of("RIGHT", "LEFT"), restored.getWeaponGroups().get(0).getSlots());
        assertTrue(restored.getWeaponGroups().get(1).getSlots().isEmpty());
        assertEquals(List.of("B", "A", "C"), restored.getModuleSlots());
        assertEquals(STOCK, restored.getStationModules().get("B"));
        assertEquals(8, restored.getModuleVariant("B").getNumFluxVents());
        assertSame(stockModule, restored.getModuleVariant("A"));
        assertNull(restored.getModuleVariant("C"));
        restored.getModuleVariant("B").setNumFluxVents(9);
        assertFalse(CoopNativeShipVariant.matches(restored, proof));
        assertEquals(8, fittedModule.getNumFluxVents());
    }

    @Test void wrongHullMalformedProofAndDifferentStockDefinitionCannotMaterialize() {
        settings();
        var hull = hull("ziggurat", "ziggurat");
        var source = new HullVariantSpec(STOCK, hull);
        source.setSource(VariantSource.STOCK);
        stock.put(STOCK, source);
        String proof = CoopNativeShipVariant.capture(source);
        assertNotSame(source, CoopNativeShipVariant.materialize(proof, "ziggurat"));
        assertThrows(IllegalArgumentException.class, () -> CoopNativeShipVariant.materialize(proof, "another-hull"));
        assertThrows(IllegalArgumentException.class, () -> CoopNativeShipVariant.materialize(proof + " ", "ziggurat"));
        assertThrows(IllegalArgumentException.class, () -> CoopNativeShipVariant.materialize("a".repeat(18_001), "ziggurat"));
        source.setNumFluxVents(1);
        assertThrows(IllegalArgumentException.class, () -> CoopNativeShipVariant.materialize(proof, "ziggurat"));
    }

    private void settings() {
        Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(), new Class<?>[]{SettingsAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHullSpec" -> hulls.get(args[0]);
                    case "createEmptyVariant" -> new HullVariantSpec((String) args[0], (g) args[1]);
                    case "doesVariantExist" -> stock.containsKey(args[0]);
                    case "getVariant" -> stock.get(args[0]);
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                }));
    }

    private g hull(String id, String base) {
        var hull = new g(id);
        hull.setHullId(id);
        hull.setBaseHullId(base);
        hulls.put(id, hull);
        return hull;
    }

    private static Y slot(String id, WeaponType type) {
        return new Y(id, type, WeaponSize.SMALL, null, new Vector2f(), null, 0, 360);
    }

    // Native variant APIs resolve these definitions through game registries. Keep the fixture
    // entries isolated so the refit itself can run headlessly without a campaign or renderer.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> registry(String owner, String field) throws ReflectiveOperationException {
        var definitions = Class.forName("com.fs.starfarer.loading." + owner).getDeclaredField(field);
        definitions.setAccessible(true);
        return (Map<String, Object>) definitions.get(null);
    }
}
