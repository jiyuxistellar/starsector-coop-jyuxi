package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.intel.misc.CryosleeperIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.HypershuntIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.MapMarkerIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateHaulerIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.WormholeIntel;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The original Intel and the original landmark both participate in native colony range checks. */
final class NativeExplorationSites {
    private static final List<Class<? extends MapMarkerIntel>> TYPES = List.of(CryosleeperIntel.class, HypershuntIntel.class);
    private static final String CLEARED = "$defenderFleetDefeated";
    private static final String USABLE = "$usable";
    private static final int KNOWN = 1, DEFEATED = 2, ONLINE = 4;
    private static final String FIELD = "knownAncientSites";

    private static boolean landmark(SectorEntityToken site) {
        return site != null && site.isAlive() && site.getContainingLocation() != null && site.getMemoryWithoutUpdate() != null
                && (Entities.DERELICT_CRYOSLEEPER.equals(site.getCustomEntityType()) || Entities.CORONAL_TAP.equals(site.getCustomEntityType()));
    }

    private static String address(SectorAPI sector, SectorEntityToken site) {
        try {
            String key = CoopWorldIdentityRegistry.entityKey(site);
            return key != null && !key.isBlank() && key.length() <= 198 && CoopWorldIdentityRegistry.resolveEntity(sector, key) == site
                    ? (Entities.CORONAL_TAP.equals(site.getCustomEntityType()) ? "H:" : "C:") + key : null;
        } catch (IllegalArgumentException unavailable) {
            return null;
        }
    }

    private static Map<String, Integer> known(SectorAPI sector) {
        Map<String, Integer> sites = new LinkedHashMap<>();
        var manager = sector.getIntelManager();
        if (manager == null) return sites;
        for (var type : TYPES) for (var intel : manager.getIntel(type)) {
            if (!(intel instanceof MapMarkerIntel marker) || !marker.isPlayerVisible() || marker.isHidden() || marker.isEnded()) continue;
            var site = marker.getEntity();
            if (!landmark(site) || (type == CryosleeperIntel.class) != Entities.DERELICT_CRYOSLEEPER.equals(site.getCustomEntityType())) continue;
            String key = address(sector, site);
            if (key == null) continue;
            var memory = site.getMemoryWithoutUpdate();
            if (type == CryosleeperIntel.class && memory.getBoolean(CLEARED)
                    && memory.getFleet("$defenderFleet") == null && !memory.getBoolean(USABLE)) {
                // The original post-defender cryosleeper dialog enables colony revival.
                memory.set(USABLE, true);
            }
            sites.put(key, KNOWN | (memory.getBoolean(CLEARED) ? DEFEATED : 0) | (memory.getBoolean(USABLE) ? ONLINE : 0));
        }
        return sites;
    }

    static void write(SectorAPI sector, Map<String, Object> envelope) {
        var state = known(sector);
        envelope.put(FIELD, state);
        envelope.put("shuntRepairDays", repairDays(sector, state));
    }

    private static Map<String,Object> repairDays(SectorAPI sector,Map<String,Integer> sites) {
        Map<String,Object> result = new LinkedHashMap<>();
        for (var e : sites.entrySet()) {
            if (!e.getKey().startsWith("H:") || (e.getValue() & ONLINE) == 0) continue;
            var site = CoopWorldIdentityRegistry.resolveEntity(sector,e.getKey().substring(2));
            if (site == null) continue;
            var memory = site.getMemoryWithoutUpdate();
            float days = memory.getBoolean("$beingRepaired") ? memory.getExpire("$beingRepaired") : 0;
            if (Float.isFinite(days) && days >= 0 && days <= 5) result.put(e.getKey(),Math.round(days*100));
        }
        return result;
    }

    private static Map<String, Integer> read(Map<String, Object> envelope) {
        if (!(envelope.get(FIELD) instanceof Map<?, ?> raw) || raw.size() > 32) return null;
        Map<String, Integer> parsed = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.length() <= 2 || key.length() > 200
                    || !(key.startsWith("C:") || key.startsWith("H:"))
                    || !(entry.getValue() instanceof Number value)) return null;
            int state = value.intValue();
            if (state != value.doubleValue() || (state & KNOWN) == 0 || (state & ~7) != 0) return null;
            parsed.put(key, state);
        }
        return parsed;
    }

    private static void reveal(SectorAPI sector, SectorEntityToken site) {
        if (site.isDiscoverable()) site.setDiscoverable(false);
        if (Entities.DERELICT_CRYOSLEEPER.equals(site.getCustomEntityType())) {
            if (CryosleeperIntel.getCryosleeperIntel(site) == null) new CryosleeperIntel(site, null);
        } else {
            if (HypershuntIntel.getHypershuntIntel(site) == null) new HypershuntIntel(site, null);
            sector.getPlayerMemoryWithoutUpdate().set("$knowsWhereCorTap", true);
        }
    }

    static Map<String, Object> authority(SectorAPI sector, CampaignFleetAPI visitor, Map<String, Object> request) {
        var guest = read(request);
        if (guest == null || sector.getIntelManager() == null) return Map.of();
        var authority = known(sector);
        if (visitor != null && visitor.isAlive() && !visitor.isDespawning() && visitor.getBattle() == null) {
            boolean discovered = false;
            for (String key : guest.keySet()) {
                if (authority.containsKey(key)) continue;
                var site = CoopWorldIdentityRegistry.resolveEntity(sector, key.substring(2));
                if (landmark(site) && key.equals(address(sector, site)) && NativeCareerMissions.near(visitor, site)) {
                    reveal(sector, site);
                    discovered = true;
                }
            }
            if (discovered) authority = known(sector);
        }
        // Discovery may originate with a visitor. Defeat and repair require the authority's own native state.
        var timers = repairDays(sector,authority);
        var remote = request.get("shuntRepairDays") instanceof Map<?,?> map ? map : Map.of();
        timers.entrySet().removeIf(e -> remote.get(e.getKey()) instanceof Number n && n.longValue() == ((Number)e.getValue()).longValue());
        authority.entrySet().removeIf(e -> !timers.containsKey(e.getKey()) && (guest.getOrDefault(e.getKey(), 0) & e.getValue()) == e.getValue());
        return authority.isEmpty() ? Map.of() : Map.of(FIELD, authority,"shuntRepairDays",timers);
    }

    static void apply(SectorAPI sector, Map<String, Object> envelope) {
        var snapshot = read(envelope);
        var fleet = sector.getPlayerFleet();
        if (snapshot == null || sector.getIntelManager() == null || fleet == null || fleet.getBattle() != null) return;
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        for (var entry : snapshot.entrySet()) {
            var site = CoopWorldIdentityRegistry.resolveEntity(sector, entry.getKey().substring(2));
            if (!landmark(site) || !entry.getKey().equals(address(sector, site)) || dialog != null && dialog.getInteractionTarget() == site) continue;
            reveal(sector, site);
            var memory = site.getMemoryWithoutUpdate();
            if ((entry.getValue() & DEFEATED) != 0) {
                memory.unset("$hasDefenders");
                memory.unset("$defenderFleet");
                memory.set(CLEARED, true);
                site.removeScriptsOfClass(com.fs.starfarer.api.impl.campaign.rulecmd.salvage.FleetAdvanceScript.class);
            }
            if ((entry.getValue() & ONLINE) != 0) {
                memory.set(USABLE, true);
                if (entry.getKey().startsWith("H:") && envelope.get("shuntRepairDays") instanceof Map<?,?> timers
                        && timers.get(entry.getKey()) instanceof Number n && n.intValue() == n.doubleValue()
                        && n.intValue() >= 0 && n.intValue() <= 500) {
                    if (n.intValue() == 0) memory.unset("$beingRepaired");
                    else memory.set("$beingRepaired", true, n.intValue()/100f);
                }
            }
        }
    }

    static String detail(IntelInfoPlugin intel) {
        if (intel instanceof GateHaulerIntel hauler && hauler.getAction() != null) {
            return switch (hauler.getAction()) {
                case OUTBOUND -> "运输船正在离开";
                case DEEP_SPACE_TRANSIT -> "运输船正在深空航行";
                case INBOUND -> "运输船正在抵达";
                case DEPLOYING -> "运输船正在部署星门";
            };
        }
        if (intel instanceof WormholeIntel wormhole && wormhole.getEntity() != null) {
            float days = wormhole.getEntity().getMemoryWithoutUpdate().getExpire(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY);
            return days > 0 && Float.isFinite(days) ? "虫洞稳定还需 " + (int) Math.ceil(days) + " 天" : "虫洞已稳定";
        }
        return "";
    }
}
