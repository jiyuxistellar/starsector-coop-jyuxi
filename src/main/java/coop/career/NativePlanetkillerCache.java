package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.Map;

/** Authorized recovery of the stock cache once its native defenders have been resolved. */
final class NativePlanetkillerCache {
    static final String ACTION_PREFIX = "PK_CACHE:";
    static final String AWARD = "planetkiller-cache";
    private static final String STOCK_SYSTEM = "$core_pkSystem";
    private static final String STOCK_CACHE = "$core_pkCache";
    private static final String RECOVERED = "$pk_recovered";
    private static final String COMPLETED = "$pk_completed";
    private static final String DEFENDERS_DEFEATED = "$defenderFleetDefeated";
    private static final String DEFENDER_FLEET = "$defenderFleet";

    private final SectorAPI sector;
    private final CareerEntitlements entitlements;
    private final Map<String, String> claims;

    NativePlanetkillerCache(SectorAPI sector, CareerEntitlements entitlements) {
        this.sector = sector;
        this.entitlements = entitlements;
        claims = CareerBoard.table(sector.getPersistentData(), "planetkillerCacheClaim");
    }

    static boolean isNativeInput(String option) {
        return "PK_CACHE_SALVAGE".equals(option) || "pk_salvage2".equals(option);
    }

    static String action(SectorEntityToken cache) {
        return ACTION_PREFIX + CareerBoard.hash(cache.getId());
    }

    boolean pending(String mission) {
        String raw = claims.get(mission);
        return raw != null && "PENDING".equals(CoopJson.parseObject(raw).get("state"));
    }

    SectorEntityToken available(RecoverAPlanetkiller mission, CampaignFleetAPI actor) {
        if (!claims.isEmpty() || actor == null || !actor.isAlive() || mission.isEnding() || mission.isEnded()
                || mission.getCurrentStage() != RecoverAPlanetkiller.Stage.RECOVER_PK) return null;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(NativePlanetkillerRelay.REF) != mission || !memory.getBoolean("$pk_inProgress")
                || memory.getBoolean(COMPLETED) || memory.getBoolean(RECOVERED)) return null;
        var cache = uniqueCache();
        return secured(cache) && NativeCareerMissions.near(actor, cache) ? cache : null;
    }

    boolean begin(String identity, RecoverAPlanetkiller mission, String player, CampaignFleetAPI actor, String option) {
        var cache = available(mission, actor);
        if (cache == null || !action(cache).equals(option)) return false;
        claims.put(identity, CoopNexCommandLedger.json(Map.of("cache", cache.getId(), "player", player, "state", "PENDING")));
        advance(identity, mission);
        return true;
    }

    void resume(Map<String, ?> identities) {
        for (String identity : claims.keySet()) {
            if (identities.get(identity) instanceof RecoverAPlanetkiller mission) advance(identity, mission);
        }
    }

    void advance(String identity, RecoverAPlanetkiller mission) {
        if (!pending(identity)) return;
        var claim = CoopJson.parseObject(claims.get(identity));
        String cacheId = (String) claim.get("cache");
        var system = cacheSystem();
        if (system == null) return;
        var cache = system.getEntityById(cacheId);
        if (cache != null && !identifies(cache, system)) return;
        var global = sector.getMemoryWithoutUpdate();
        if (global == null) return;
        if (mission.getCurrentStage() == RecoverAPlanetkiller.Stage.RECOVER_PK) {
            if (global.get(NativePlanetkillerRelay.REF) != mission || !secured(cache)
                    || !cache.isAlive() || cache.isExpired()) return;
            global.set(COMPLETED, true, 0f);
            global.set(RECOVERED, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != RecoverAPlanetkiller.Stage.COMPLETED || !global.getBoolean(RECOVERED)) return;

        // Retire the original cache before exposing the personal delivery. The saved claim survives
        // a reload after retirement and the existing entitlement receipt deduplicates the handoff.
        if (cache != null && !cache.isExpired()) cache.setExpired(true);
        entitlements.reserveAsset(identity, AWARD, "行星杀手回收任务", "回收的行星杀手", (String) claim.get("player"),
                "SPECIAL", Items.PLANETKILLER, "", 1, false);
        claim.put("state", "RESERVED");
        claims.put(identity, CoopNexCommandLedger.json(claim));
    }

    private StarSystemAPI cacheSystem() {
        if (!(sector.getPersistentData().get(STOCK_SYSTEM) instanceof StarSystemAPI system)) return null;
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && system.getId() != null && system.getId().equals(memory.getString(STOCK_SYSTEM)) ? system : null;
    }

    private SectorEntityToken uniqueCache() {
        var system = cacheSystem();
        if (system == null) return null;
        SectorEntityToken candidate = null;
        for (var entity : system.getAllEntities()) {
            if (!entity.isAlive() || entity.isExpired() || !identifies(entity, system)) continue;
            if (candidate != null) return null;
            candidate = entity;
        }
        return candidate;
    }

    private static boolean identifies(SectorEntityToken entity, StarSystemAPI system) {
        var memory = entity.getMemoryWithoutUpdate();
        return entity.getContainingLocation() == system && Entities.HIDDEN_CACHE.equals(entity.getCustomEntityType())
                && entity.getId() != null && !entity.getId().isBlank() && memory != null
                && memory.getBoolean(STOCK_CACHE);
    }

    private static boolean secured(SectorEntityToken cache) {
        if (cache == null) return false;
        var memory = cache.getMemoryWithoutUpdate();
        return memory.getBoolean(DEFENDERS_DEFEATED) && memory.getFleet(DEFENDER_FLEET) == null;
    }
}
