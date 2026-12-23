package coop.save;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;

import java.util.List;
import java.util.Map;

/** Personal built-in Nexerelin background state, independent from the shared sector creation profile. */
final class NexOpeningBackground {
    static final String DEBT = "nex_unpaid_debt";
    private static final String NONE = "nex_none";
    private static final String SELECTED = "$nex_selected_background";
    private static final String FACTION = "$nex_selected_background_faction";
    private static final String SETTLED = "$nex_defeatedDebtBackgroundTarget";
    private static final String TARGET = "$nex_debtBackgroundTarget";
    private NexOpeningBackground() { }

    static Map<String, String> capture(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null) return Map.of();
        String id = selected(memory);
        if (!supported(id)) return Map.of();
        String faction = id.isEmpty() ? "" : memory.getString(FACTION);
        if (!id.isEmpty() && (faction == null || faction.isBlank() || sector.getFaction(faction) == null)) return Map.of();
        if (!DEBT.equals(id)) return Map.of("id", id, "faction", faction, "settled", "false", "system", "");
        var target = memory.get(TARGET);
        String system = target instanceof CampaignFleetAPI fleet && fleet.getStarSystem() != null ? fleet.getStarSystem().getId() : "";
        if (system.isBlank() && sector.getIntelManager() != null) {
            system=sector.getIntelManager().getIntel(exerelin.campaign.backgrounds.CharacterBackgroundIntel.class).stream()
                    .filter(intel -> !intel.isEnding() && !intel.isEnded() && intel instanceof exerelin.campaign.backgrounds.CharacterBackgroundIntel)
                    .map(intel -> ((exerelin.campaign.backgrounds.CharacterBackgroundIntel)intel).getLocation())
                    .filter(java.util.Objects::nonNull).map(com.fs.starfarer.api.campaign.StarSystemAPI::getId).findFirst().orElse("");
        }
        return Map.of("id", id, "faction", faction, "settled", Boolean.toString(memory.getBoolean(SETTLED)), "system", system);
    }

    static boolean settled(Object raw) { return raw instanceof Map<?, ?> row && "true".equals(row.get("settled")); }

    static void restore(SectorAPI sector, Object raw, boolean undo) {
        if (!(raw instanceof Map<?, ?> row) || !(row.get("id") instanceof String id) || !supported(id)
                || !(row.get("faction") instanceof String faction) || faction.length() > 100
                || (id.isEmpty() ? !faction.isEmpty() : faction.isBlank() || sector.getFaction(faction) == null)
                || !("true".equals(row.get("settled")) || "false".equals(row.get("settled")))
                || !(row.get("system") instanceof String location) || location.length() > 160
                || !DEBT.equals(id) && (settled(row) || !location.isEmpty()))
            throw new IllegalArgumentException("争霸背景归档无效");
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || sector.getIntelManager() == null) throw new IllegalStateException("个人背景尚未载入");
        String current = selected(memory);
        if (!supported(current))
            throw new IllegalStateException("本人的旧档背景选择与归档不同");
        boolean changed = !id.equals(current) || !id.isEmpty() && !faction.equals(memory.getString(FACTION));
        if (changed || !DEBT.equals(id)) {
            memory.unset(SETTLED);
            memory.unset(TARGET);
            removeDebtAccount(sector);
        }
        if (id.isEmpty()) {
            memory.unset(SELECTED);
            memory.unset(FACTION);
            removeIntel(sector);
            return;
        }
        memory.set(SELECTED, id);
        memory.set(FACTION, faction);
        if (settled(row)) {
            memory.set(SETTLED, true);
            removeDebtAccount(sector);
        } else if (undo) memory.unset(SETTLED);
        var intel = sector.getIntelManager().getIntel(exerelin.campaign.backgrounds.CharacterBackgroundIntel.class).stream()
                .filter(item -> !item.isEnding() && !item.isEnded()).findFirst().orElse(null);
        if (intel == null) {
            intel = new exerelin.campaign.backgrounds.CharacterBackgroundIntel(faction);
            sector.getIntelManager().addIntel(intel, true);
        }
        if (intel instanceof exerelin.campaign.backgrounds.CharacterBackgroundIntel character) {
            character.setFactionId(faction);
            var system = location.isBlank() ? null : sector.getStarSystem(location);
            if (character.getLocation() == null || changed || undo) character.setLocation(system);
        }
    }

    private static boolean supported(String id) { return id.isEmpty() || DEBT.equals(id) || NONE.equals(id); }

    private static String selected(MemoryAPI memory) {
        String id = memory.getString(SELECTED);
        return id == null || id.isBlank() ? "" : id;
    }

    private static void removeDebtAccount(SectorAPI sector) {
        if (sector.getListenerManager() != null)
            sector.getListenerManager().removeListenerOfClass(exerelin.campaign.backgrounds.scripts.HeavyDebtObligation.class);
    }

    private static void removeIntel(SectorAPI sector) {
        if (sector.getIntelManager() != null)
            for (var intel : List.copyOf(sector.getIntelManager().getIntel(exerelin.campaign.backgrounds.CharacterBackgroundIntel.class)))
                sector.getIntelManager().removeIntel(intel);
    }

    static Object currentTarget(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory == null ? null : memory.get(TARGET);
    }

    static void restoreTarget(SectorAPI sector, Object target) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory != null) {
            if (target == null) memory.unset(TARGET);
            else memory.set(TARGET, target);
        }
    }

    static boolean alreadySettled(SectorAPI sector) {
        return sector.getMemoryWithoutUpdate() != null && sector.getMemoryWithoutUpdate().getBoolean(SETTLED);
    }

    static void revertNewBackground(SectorAPI sector, Map<String,Object> original) {
        if (original.containsKey("nexBackground") || sector.getMemoryWithoutUpdate() == null) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (!DEBT.equals(memory.getString(SELECTED))) return;
        memory.unset(SELECTED);
        memory.unset(FACTION);
        memory.unset(SETTLED);
        removeIntel(sector);
    }
}
