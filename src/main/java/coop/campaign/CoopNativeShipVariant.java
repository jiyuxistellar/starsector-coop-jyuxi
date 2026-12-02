package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponType;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import com.fs.starfarer.api.loading.WeaponGroupType;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/** The native variant part of a ship receipt. The caller owns the member and its physical state. */
public final class CoopNativeShipVariant {
    private static final int MAX_PROOF = 18_000;
    private static final int MAX_MODULES = 32;
    private static final int MAX_WINGS = 32;
    private static final CoopStoredShipDetails REFIT = new CoopStoredShipDetails(CoopNativeShipVariant.class);

    private record Module(String slot, String configuredVariant, Fitted child) { }

    private record Fitted(CoopShipDetail fit, VariantSource source, String original, String display,
                          boolean goal, boolean autoAssign, int wingSlots, List<String> tags, List<Module> modules) {
        Map<String, Object> wire() {
            var row = new LinkedHashMap<String, Object>();
            row.put("fit", fit.canonicalKey());
            row.put("source", optional(source == null ? null : source.name()));
            row.put("original", optional(original));
            row.put("display", optional(display));
            row.put("goal", goal ? 1 : 0);
            row.put("autoAssign", autoAssign ? 1 : 0);
            row.put("wingSlots", wingSlots);
            row.put("tags", tags);
            var children = new ArrayList<List<Object>>();
            for (var module : modules) {
                children.add(List.of(module.slot(), optional(module.configuredVariant()),
                        module.child() == null ? "" : module.child().wire()));
            }
            row.put("modules", children);
            return row;
        }
    }

    public static String capture(ShipVariantAPI variant) {
        return proof(capture(variant, 0));
    }

    public static boolean matches(ShipVariantAPI variant, String expected) {
        return variant != null && expected != null && expected.equals(capture(variant));
    }

    public static ShipVariantAPI materialize(String expected, String baseHull) {
        var fitted = parse(expected);
        var hull = Global.getSettings().getHullSpec(fitted.fit().hullSpecId());
        if (hull == null || !baseHull.equals(hull.getBaseHullId()))
            throw new IllegalArgumentException("Variant receipt does not name the expected base hull");
        var result = create(fitted);
        if (!matches(result, expected)) throw new IllegalArgumentException("Native fitted variant differs from its receipt");
        return result;
    }

    private static String proof(Fitted fitted) {
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("version", 1);
        envelope.put("variant", fitted.wire());
        var encoded = CoopNexCommandLedger.json(envelope);
        requireProofSize(encoded);
        return encoded;
    }

    private static Fitted capture(ShipVariantAPI variant, int depth) {
        requireDepth(depth);
        Objects.requireNonNull(variant, "variant");
        var detail = REFIT.captureVariantRefit(variant, "", "", 0f, 1f, Map.of());
        var modules = new ArrayList<Module>();
        var stationModules = variant.getStationModules();
        if (stationModules.size() > MAX_MODULES) throw new IllegalArgumentException("Too many station module slots");
        for (var entry : stationModules.entrySet()) {
            var child = variant.getModuleVariant(entry.getKey());
            modules.add(new Module(entry.getKey(), entry.getValue(), child == null ? null : capture(child, depth + 1)));
        }
        return new Fitted(detail, variant.getSource(), variant.getOriginalVariant(),
                variant.getDisplayName(), variant.isGoalVariant(), variant.isMayAutoAssignWeapons(),
                variant.getWings().size(), List.copyOf(new TreeSet<>(variant.getTags())), List.copyOf(modules));
    }

    private static Fitted parse(String expected) {
        requireProofSize(expected);
        var payload = CoopJson.parseObject(expected);
        if (!Long.valueOf(1).equals(payload.get("version"))) throw new IllegalArgumentException("Unknown variant receipt version");
        var result = fitted(payload.get("variant"), 0);
        if (!expected.equals(proof(result))) throw new IllegalArgumentException("Noncanonical fitted variant receipt");
        return result;
    }

    private static Fitted fitted(Object value, int depth) {
        requireDepth(depth);
        if (!(value instanceof Map<?, ?> row) || !(row.get("modules") instanceof List<?> rawModules)
                || rawModules.size() > MAX_MODULES || !(row.get("tags") instanceof List<?> rawTags))
            throw new IllegalArgumentException("Invalid variant fields");
        var detail = CoopShipDetail.decode(string(row.get("fit")));
        if (!detail.modules().isEmpty() || detail.hullSpecId().isBlank() || !detail.memberId().isEmpty()
                || !detail.shipName().isEmpty() || detail.baseCR() != 0f || detail.hullFraction() != 1f
                || detail.vents() < 0 || detail.caps() < 0
                || detail.vents() > 1_000 || detail.caps() > 1_000)
            throw new IllegalArgumentException("Invalid fitted equipment");
        if (!(row.get("wingSlots") instanceof Long wingSlots) || wingSlots < 0 || wingSlots > MAX_WINGS)
            throw new IllegalArgumentException("Invalid fitted wing slots");
        for (var index : detail.wings().keySet()) {
            int bay = Integer.parseInt(index);
            if (bay < 0 || bay >= wingSlots) throw new IllegalArgumentException("Wing outside fitted wing slots");
        }
        var tags = new TreeSet<String>();
        for (var tag : rawTags) tags.add(string(tag));
        var slots = new HashSet<String>();
        var modules = new ArrayList<Module>();
        for (var field : rawModules) {
            if (!(field instanceof List<?> entry) || entry.size() != 3) throw new IllegalArgumentException("Invalid module receipt");
            String slot = string(entry.get(0));
            if (!slots.add(slot)) throw new IllegalArgumentException("Duplicate module slot");
            modules.add(new Module(slot, optionalString(entry.get(1)),
                    "".equals(entry.get(2)) ? null : fitted(entry.get(2), depth + 1)));
        }
        String source = optionalString(row.get("source"));
        return new Fitted(detail, source == null ? null : VariantSource.valueOf(source), optionalString(row.get("original")),
                optionalString(row.get("display")), flag(row.get("goal")), flag(row.get("autoAssign")), wingSlots.intValue(),
                List.copyOf(tags), List.copyOf(modules));
    }

    private static ShipVariantAPI create(Fitted fitted) {
        var settings = Global.getSettings();
        var detail = fitted.fit();
        var id = detail.baseVariantId();
        if (fitted.source() == VariantSource.STOCK) {
            var stock = REFIT.stockVariantOrNull(id);
            if (stock == null || !matches(stock, proof(fitted))) throw new IllegalArgumentException("Local stock variant differs");
            return stock.clone();
        }
        var hull = settings.getHullSpec(detail.hullSpecId());
        if (hull == null || !detail.hullSpecId().equals(hull.getHullId())) throw new IllegalArgumentException("Unknown fitted hull spec");
        var result = settings.createEmptyVariant(id, hull);
        if (result == null) throw new IllegalArgumentException("Local engine could not create the fitted variant");
        REFIT.applyVariantRefit(result, detail);
        if (result.getWings().size() < fitted.wingSlots()) result.setWingId(fitted.wingSlots() - 1, null);
        // The RC8 variant exposes these native sets live. Its combined addPermaMod API can add an
        // unwanted perma entry for an S-modded built-in, and cannot restore built-in S-mod markers.
        result.getPermaMods().retainAll(detail.permaMods());
        result.getSMods().clear();
        result.getSMods().addAll(detail.sMods());
        result.getSModdedBuiltIns().clear();
        result.getSModdedBuiltIns().addAll(detail.sModdedBuiltIns());
        var groups = result.getWeaponGroups();
        groups.clear();
        for (var stored : detail.weaponGroups()) {
            var group = new WeaponGroupSpec(stored.alternating() ? WeaponGroupType.ALTERNATING : WeaponGroupType.LINKED);
            group.setAutofireOnByDefault(stored.autofire());
            stored.slots().forEach(group::addSlot);
            groups.add(group); // RC8's addWeaponGroup skips empty placeholders and changes later indices.
        }
        result.setHullVariantId(id);
        result.setOriginalVariant(fitted.original());
        result.setSource(fitted.source());
        result.setVariantDisplayName(fitted.display());
        result.setGoalVariant(fitted.goal());
        result.setMayAutoAssignWeapons(fitted.autoAssign());
        result.clearTags();
        fitted.tags().forEach(result::addTag);
        var slots = result.getStationModules();
        slots.clear();
        for (var module : fitted.modules()) {
            var slot = result.getSlot(module.slot());
            if (slot == null || slot.getWeaponType() != WeaponType.STATION_MODULE)
                throw new IllegalArgumentException("Unknown station module slot");
            slots.put(module.slot(), module.configuredVariant());
            if (module.child() != null) result.setModuleVariant(module.slot(), create(module.child()));
            // setModuleVariant replaces the defined stock id for private overrides in RC8.
            slots.put(module.slot(), module.configuredVariant());
        }
        return result;
    }

    private static List<String> optional(String value) {
        return value == null ? List.of() : List.of(value);
    }

    private static String optionalString(Object value) {
        if (!(value instanceof List<?> parts) || parts.size() > 1) throw new IllegalArgumentException("Invalid optional variant string");
        return parts.isEmpty() ? null : string(parts.get(0));
    }

    private static String string(Object value) {
        if (value instanceof String text) return text;
        throw new IllegalArgumentException("Invalid variant string");
    }

    private static boolean flag(Object value) {
        if (Long.valueOf(1).equals(value)) return true;
        if (Long.valueOf(0).equals(value)) return false;
        throw new IllegalArgumentException("Invalid fitted variant flag");
    }

    private static void requireDepth(int depth) {
        if (depth > CoopShipDetail.MAX_MODULE_NESTING) throw new IllegalArgumentException("Variant modules nest too deeply");
    }

    private static void requireProofSize(String expected) {
        if (expected == null || expected.isEmpty() || expected.length() > MAX_PROOF)
            throw new IllegalArgumentException("Variant receipt exceeds its size budget");
    }
}
