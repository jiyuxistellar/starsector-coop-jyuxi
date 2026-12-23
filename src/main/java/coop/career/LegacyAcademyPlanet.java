package coop.career;

import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;

import java.util.Objects;

/** Resolves an obsolete reference only when the same native planet still exists in the world. */
final class LegacyAcademyPlanet {
    private LegacyAcademyPlanet() {}

    static MemoryAPI originalMarker(BaseHubMission mission,String flag) {
        String reason=mission.getReason();
        var changes=mission.getChanges();
        if (reason==null || reason.isBlank() || changes==null) return null;
        MemoryAPI original=null;
        for (var change:changes) {
            if (!(change instanceof BaseHubMission.VariableSet key) || !flag.equals(key.key)) continue;
            if (key.memory==null || !key.removeOnMissionOver || original!=null && original!=key.memory) return null;
            original=key.memory;
        }
        if (original==null || !original.getBoolean(flag)) return null;
        for (var change:changes) if (change instanceof BaseHubMission.MadeImportant mark
                && original==mark.memory && reason.equals(mark.reason)) return original;
        return null;
    }

    static PlanetAPI fromMarker(SectorAPI sector,BaseHubMission mission,String flag) {
        var memory=originalMarker(mission,flag);
        if (memory==null || sector.getStarSystems()==null) return null;
        PlanetAPI found=null;
        for (var system:sector.getStarSystems()) {
            if (system==null || system.getPlanets()==null) continue;
            for (var planet:system.getPlanets()) {
                if (planet==null || !planet.isAlive() || planet.getMemoryWithoutUpdate()!=memory || planet.getId()==null
                        || planet.getContainingLocation()!=system || sector.getEntityById(planet.getId())!=planet) continue;
                if (found!=null && found!=planet) return null;
                found=planet;
            }
        }
        return found;
    }

    static PlanetAPI replacement(SectorAPI sector,PlanetAPI saved) {
        if (saved==null || saved.getId()==null || saved.getSpec()==null || saved.getMarket()==null) return null;
        var system=saved.getStarSystem();
        if (system==null || system.getPlanets()==null || system.getPlanets().stream().anyMatch(planet->planet==saved)) return null;
        if (!(sector.getEntityById(saved.getId()) instanceof PlanetAPI live) || live==saved || !live.isAlive()
                || live.getStarSystem()!=system || live.getContainingLocation()!=system || system.getPlanets().stream().noneMatch(planet->planet==live)
                || live.getSpec()==null || !Objects.equals(live.getTypeId(),saved.getTypeId()) || live.getRadius()!=saved.getRadius()
                || live.getMarket()==null || !Objects.equals(live.getMarket().getId(),saved.getMarket().getId())
                || saved.getMarket().getId()==null || live.getMemoryWithoutUpdate()==null) return null;
        return live;
    }
}
