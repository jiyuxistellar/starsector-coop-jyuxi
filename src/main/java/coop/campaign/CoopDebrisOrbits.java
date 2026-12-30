package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.campaign.CoopOrbitSync.OrbitEntry;
import coop.handshake.CoopChecksum;
import coop.util.CoopLog;
import java.util.*;

/** A generated RC8 debris field can share the exact orbit of a planet.
 * Never offer terrain to the ordinary radius/period fallback. Only H supplies
 * phase. The local terrain, focus, drop cursor, mutex and salvage rights stay local. */
final class CoopDebrisOrbits {
    private static final String PREFIX = "debris33/";
    private final Map<String,Long> revisions = new HashMap<>();

    void clear() { revisions.clear(); }
    static boolean tagged(OrbitEntry row) { return row.entityId().startsWith(PREFIX); }

    private record Field(CampaignTerrainAPI token, OrbitEntry row) {}
    private static Field identify(LocationAPI location, CampaignTerrainAPI token) {
        if (token == null || token.getContainingLocation() != location || !token.isAlive()
                || !(token.getOrbit() instanceof CircularOrbitWithSpinAPI)
                || !(token.getPlugin() instanceof DebrisFieldTerrainPlugin plugin)
                || plugin.getClass() != DebrisFieldTerrainPlugin.class || plugin.getEntity() != token
                || plugin.getParams() == null
                || plugin.getParams().source != DebrisFieldTerrainPlugin.DebrisFieldSource.GEN) return null;
        var focus = token.getOrbit().getFocus();
        // RC8 also generates debris in a circular orbit around the system's
        // LocationToken. Match the actual centre object, never a nearby token.
        boolean center=focus!=null && !(focus instanceof PlanetAPI || focus instanceof JumpPointAPI)
                && location instanceof StarSystemAPI system && system.getCenter()==focus;
        if (!(focus instanceof PlanetAPI || focus instanceof JumpPointAPI || center) || focus.getContainingLocation() != location
                || focus.getId() == null || focus.getId().isBlank() || token.getId() == null
                || token.getId().isBlank()) return null;
        float radius = token.getCircularOrbitRadius(), period = token.getCircularOrbitPeriod();
        float width = plugin.getParams().bandWidthInEngine, angle = token.getCircularOrbitAngle();
        if (!Float.isFinite(radius) || radius <= 0 || !Float.isFinite(period) || period <= 0
                || !Float.isFinite(angle) || !Float.isFinite(width) || width <= 0) return null;
        var memory = token.getMemoryWithoutUpdate();
        if (memory == null || !memory.contains(MemFlags.SALVAGE_SEED)) return null;
        long seed = memory.getLong(MemFlags.SALVAGE_SEED);
        String key = PREFIX + CoopChecksum.sha256Text((center ? "center/" : focus instanceof JumpPointAPI ? "jump/" : "")+token.getId()+"\n"+seed+"\n"+Float.toHexString(width));
        return new Field(token,new OrbitEntry(key,focus.getId(),radius,period,angle));
    }

    private static Map<String,Field> fields(LocationAPI location) {
        var result = new LinkedHashMap<String,Field>();
        var ambiguous = new HashSet<String>();
        var terrains = location.getTerrainCopy();
        if (terrains == null) return result;
        for (var token : terrains) {
            try {
                if (token == null || !"debris_field".equals(token.getType())) continue;
                var field = identify(location,token);
                if (field == null) continue;
                String key = field.row().entityId();
                if (result.putIfAbsent(key,field) != null) ambiguous.add(key);
            } catch (RuntimeException | LinkageError invalid) {
                CoopLog.warn(CoopDebrisOrbits.class,"B16 invalid native orbit; leaving terrain untouched",invalid);
            }
        }
        ambiguous.forEach(result::remove);
        return result;
    }

    static void append(LocationAPI location, List<OrbitEntry> out) {
        for (var field : fields(location).values()) out.add(field.row());
    }

    int apply(String locationId, LocationAPI location, long seq, List<OrbitEntry> entries) {
        if (seq <= revisions.getOrDefault(locationId, -1L) || entries.stream().noneMatch(CoopDebrisOrbits::tagged))
            return 0;
        revisions.put(locationId,seq);
        var local = fields(location);
        var unique = new HashSet<String>();
        for (var e : entries) if (tagged(e) && !unique.add(e.entityId())) local.remove(e.entityId());
        int count = 0;
        for (var e : entries) {
            var field = local.get(e.entityId());
            if (field == null) continue;
            var here = field.row();
            if (!here.focusId().equals(e.focusId()) || e.radius() != here.radius()
                    || e.period() != here.period() || !Float.isFinite(e.angle())) continue;
            double error = Math.abs(Math.IEEEremainder((double)here.angle() - e.angle(),360));
            if (error < 0.00001) continue;
            var token = field.token();
            token.setCircularOrbitAngle(e.angle());
            token.getOrbit().updateLocation();
            if (error >= 1.0) CoopLog.info(CoopDebrisOrbits.class,
                    "B16 orbit aligned field="+token.getId()+" seq="+seq+" from="+here.angle()
                    +" to="+e.angle()+" radius="+e.radius()+" period="+e.period());
            count++;
        }
        return count;
    }
}
