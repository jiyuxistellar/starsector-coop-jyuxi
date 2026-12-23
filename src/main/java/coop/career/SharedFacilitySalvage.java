package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Objectives;
import coop.campaign.CoopWorldEntitySpawn;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;

/** Receipts for stable locations restored by a single checkout of a native facility. */
final class SharedFacilitySalvage {
    static final String OPTION = "coopStripFacility", STATE = "FACILITY_DISMANTLED";
    private static final String KEY = "objective|", RESTORED = "restored-facility-site.";
    private static final String TABLE = "facilityDisassembly";
    private static final String BUILT_OVER = "facilityDisassemblyBuiltOver";

    private SharedFacilitySalvage() { }

    static String key(SectorEntityToken site) {
        if (site == null || !site.isAlive() || !site.hasTag(Tags.OBJECTIVE) || site.hasTag(Tags.STORY_CRITICAL)
                || site.isExpired() || site.hasTag(Tags.FADING_OUT_AND_EXPIRING) || site.getContainingLocation() == null) return null;
        String id = CareerFacilityConstruction.key(site);
        return id == null || id.isBlank() || id.length() > 180 ? null : KEY + id;
    }

    static SectorEntityToken original(SectorAPI sector,CampaignFleetAPI actor,String key) {
        if (!key.startsWith(KEY)) return null;
        var location = actor == null ? null : actor.getContainingLocation();
        return location == null ? null : CareerFacilityConstruction.find(sector,location,key.substring(KEY.length()));
    }

    static boolean retired(SectorAPI sector,String original) {
        return sector.getPersistentData().get("coop.career." + TABLE + ".v1") instanceof Map<?,?> rows && rows.containsKey(original);
    }

    static void markBuiltOver(SectorAPI sector,String stableLocation) {
        if (stableLocation.startsWith(RESTORED))
            CareerBoard.table(sector.getPersistentData(),BUILT_OVER).put(stableLocation,"yes");
    }

    static void finish(SectorAPI sector,SectorEntityToken original,SharedWreckSalvage.Attempt attempt,
                       LocationAPI location,Set<SectorEntityToken> before) {
        if (original == null || !attempt.key().startsWith(KEY)) return;
        String id = attempt.key().substring(KEY.length());
        if (retired(sector,id)) return;
        if (location == null) return;
        var replacement = before == null ? null : location.getEntitiesWithTag(Tags.STABLE_LOCATION).stream()
                .filter(site -> !before.contains(site)).findFirst().orElse(null);
        boolean replay = replacement == null;
        String stable = RESTORED + attempt.nonce();
        if (replay) {
            replacement = location.addCustomEntity(stable,null,Entities.STABLE_LOCATION,Factions.NEUTRAL);
            if (replacement == null) return;
            if (original.getOrbit() != null) replacement.setOrbit(original.getOrbit().makeCopy());
            else replacement.setLocation(original.getLocation().x,original.getLocation().y);
            location.removeEntity(original);
            new Objectives(replacement).updateOrbitingEntities(location,original,replacement);
        }
        replacement.getMemoryWithoutUpdate().set(CoopWorldEntitySpawn.COOP_ENTITY_TAG,stable);
        replacement.getMemoryWithoutUpdate().set(MemFlags.RECENTLY_SALVAGED,true,30f);
        var focus = replacement.getOrbitFocus();
        var orbit = focus == null ? CoopWorldEntitySpawn.Orbit.NONE : new CoopWorldEntitySpawn.Orbit(
                CoopWorldIdentityRegistry.entityKey(focus),replacement.getCircularOrbitAngle(),
                replacement.getCircularOrbitRadius(),replacement.getCircularOrbitPeriod());
        var image = new CoopWorldEntitySpawn(stable,Entities.STABLE_LOCATION,CoopWorldIdentityRegistry.locationKey(location),
                replacement.getLocation().x,replacement.getLocation().y,0,0,Map.of(),Factions.NEUTRAL,id,orbit);
        CareerBoard.table(sector.getPersistentData(),TABLE).put(id,json(Map.of("spawn",image.encode(),"since",
                sector.getClock() == null ? 0L : sector.getClock().getTimestamp())));
        if (replay && sector.getListenerManager() != null && sector.getPlayerFaction() != null)
            ListenerUtil.reportObjectiveDestroyed(original,replacement,sector.getPlayerFaction());
    }

    static List<Map<String,Object>> snapshot(SectorAPI sector,CampaignFleetAPI guest) {
        var location = guest == null ? null : guest.getContainingLocation();
        if (location == null) return List.of();
        String address = CoopWorldIdentityRegistry.locationKey(location);
        var result = new ArrayList<Map<String,Object>>();
        for (String raw : CareerBoard.table(sector.getPersistentData(),TABLE).values()) {
            var row = CoopJson.parseObject(raw);
            var spawn = CoopWorldEntitySpawn.decode((String)row.get("spawn"));
            if (address.equals(spawn.locationId())) {
                row.put("available",CareerFacilityConstruction.find(sector,location,spawn.coopEntityId()) == null ? 0 : 1);
                result.add(row);
            }
        }
        return result;
    }

    static void apply(SectorAPI sector,Map<String,Object> fields) {
        if (!(fields.get("spawn") instanceof String serialized) || serialized.length() > 4096
                || !(fields.get("since") instanceof Number since) || !(fields.get("available") instanceof Number availability)
                || availability.longValue() < 0 || availability.longValue() > 1) return;
        var spawn = CoopWorldEntitySpawn.decode(serialized);
        if (!Entities.STABLE_LOCATION.equals(spawn.entityType()) || !spawn.coopEntityId().startsWith(RESTORED)
                || !spawn.contents().isEmpty() || spawn.consumedEntityId().isBlank()) return;
        LocationAPI location = CoopWorldIdentityRegistry.resolveLocation(sector,spawn.locationId());
        if (location == null) return;
        boolean available = availability.longValue() == 1
                && !CareerBoard.table(sector.getPersistentData(),BUILT_OVER).containsKey(spawn.coopEntityId());
        var original = CareerFacilityConstruction.find(sector,location,spawn.consumedEntityId());
        if (original != null && !original.hasTag(Tags.OBJECTIVE)) return;
        var rows = CareerBoard.table(sector.getPersistentData(),TABLE);
        var prior = rows.containsKey(spawn.consumedEntityId()) ? CoopJson.parseObject(rows.get(spawn.consumedEntityId())) : Map.of();
        if (prior.get("available") instanceof Number old && old.longValue() == 0) return;
        var stable = CareerFacilityConstruction.find(sector,location,spawn.coopEntityId());
        if (available && stable == null) {
            stable = location.addCustomEntity(spawn.coopEntityId(),null,Entities.STABLE_LOCATION,Factions.NEUTRAL);
            if (stable == null) return;
            stable.getMemoryWithoutUpdate().set(CoopWorldEntitySpawn.COOP_ENTITY_TAG,spawn.coopEntityId());
            stable.setLocation(spawn.x(),spawn.y());
            var orbit = spawn.orbit();
            var focus = orbit.isPresent() ? CareerFacilityConstruction.find(sector,location,orbit.focusId()) : null;
            if (focus != null) stable.setCircularOrbit(focus,orbit.angle(),orbit.radius(),orbit.period());
            float time = sector.getClock() == null || since.longValue() == 0L ? 30f
                    : 30f - Math.max(0f,sector.getClock().getElapsedDaysSince(since.longValue()));
            if (time > 0f) stable.getMemoryWithoutUpdate().set(MemFlags.RECENTLY_SALVAGED,true,time);
        }
        if (!available && stable != null && stable.hasTag(Tags.STABLE_LOCATION)) location.removeEntity(stable);
        if (original != null) {
            location.removeEntity(original);
            if (available && stable != null) new Objectives(stable).updateOrbitingEntities(location,original,stable);
        }
        rows.put(spawn.consumedEntityId(),json(Map.of("spawn",serialized,"since",since,"available",available ? 1 : 0)));
    }
}
