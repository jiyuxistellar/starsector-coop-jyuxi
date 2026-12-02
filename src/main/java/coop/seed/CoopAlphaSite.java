package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** RC8's TTBlackSite script creates one fixed story site at these coordinates. */
final class CoopAlphaSite {
    private static final String SYSTEM_ID = "unknown location";
    private static final String PLANET_ID = "site_alpha";

    private CoopAlphaSite() { }

    static String identityName(StarSystemAPI system, List<PlanetAPI> planets, Vector2f anchor) {
        String id = system.getId();
        if ("未知地点".equals(id) && isStorySite(system, planets, anchor)) return SYSTEM_ID;
        return id;
    }

    // Called at generation/load before the first stored snapshot, never from the pure identity builder.
    static void applyNexType(SectorAPI sector) {
        if (sector == null || Global.getSettings() == null) return;
        var status = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        if (!status.enabled() || !CoopNexVersions.supports(status.nexerelin().version())) return;
        var body = sector.getEntityById(PLANET_ID);
        if (!(body instanceof PlanetAPI)) return;
        var system = body.getStarSystem();
        if (system == null || system.getType() != StarSystemType.DEEP_SPACE) return;
        var planets = system.getPlanets();
        if (planets.size() == 1 && planets.get(0) == body && isStorySite(system, planets, system.getLocation())) {
            // Match Nexerelin 0.12.2d's alphaSiteAndSentinelWorkaround for this same story location.
            system.setType(StarSystemType.NEBULA);
        }
    }

    private static boolean isStorySite(StarSystemAPI system, List<PlanetAPI> planets, Vector2f anchor) {
        if (anchor == null || anchor.x != 4000f || anchor.y != 2500f || planets.size() != 1) return false;
        String id = system.getId();
        if (!SYSTEM_ID.equals(id) && !"未知地点".equals(id)) return false;
        if (!system.hasTag(Tags.THEME_SPECIAL) || !system.hasTag(Tags.THEME_HIDDEN)
                || !system.hasTag(Tags.THEME_UNSAFE) || system.hasTag(Tags.TEMPORARY_LOCATION)) return false;
        var body = planets.get(0);
        if (!PLANET_ID.equals(body.getId()) || body.isStar() || body.getOrbit() != null
                || !"irradiated".equals(body.getTypeId()) || body.getRadius() != 150f) return false;
        var point = body.getLocation();
        return point != null && point.x == 1200f && point.y == 300f;
    }
}
