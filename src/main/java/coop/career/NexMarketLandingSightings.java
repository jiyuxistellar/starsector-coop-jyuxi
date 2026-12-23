package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.fleet.CoopGuestMirrorHandle;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;

import static coop.compat.CoopNexCommandLedger.json;

/** The native patrol sensor test, recorded on the authority by guest, system and defending faction. */
final class NexMarketLandingSightings {
    private static final float SIGHTING_DAYS = 15f;

    private NexMarketLandingSightings() { }

    static void sample(SectorAPI sector) {
        var players = CoopGuestMirrorHandle.allCurrent();
        players.forEach((actor, mirror) -> observe(sector, actor, mirror, "", players.values()));
    }

    static boolean concealed(SectorAPI sector, String actor, MarketAPI market) {
        var mirror = CoopGuestMirrorHandle.current(actor);
        var location = market.getContainingLocation();
        if (location == null || mirror == null || mirror.getContainingLocation() != location) return false;
        String defender = market.getFactionId();
        if (!observe(sector, actor, mirror, defender, CoopGuestMirrorHandle.allCurrent().values())) return false;
        return !location.getMemoryWithoutUpdate().getBoolean(key(actor, defender));
    }

    private static boolean observe(SectorAPI sector, String actor, CampaignFleetAPI mirror, String defender,
                                   Collection<CampaignFleetAPI> players) {
        var location = mirror.getContainingLocation();
        if (location == null || location.isHyperspace()) return false;
        var memory = location.getMemoryWithoutUpdate();
        var fleets = location.getFleets();
        if (memory == null || fleets == null) return false;
        var reported = new HashSet<String>();
        try {
            for (var observer : fleets) {
                if (observer == null || observer == sector.getPlayerFleet() || players.contains(observer)
                        || !observer.isAlive() || observer.isDespawning() || observer.getContainingLocation() != location
                        || observer.getFaction() == null || observer.getFaction().isPlayerFaction()) continue;
                String faction = observer.getFaction().getId();
                if ((!defender.isEmpty() && !defender.equals(faction)) || reported.contains(faction)) continue;
                if (mirror.isVisibleToSensorsOf(observer)) {
                    memory.set(key(actor, faction), true, SIGHTING_DAYS);
                    reported.add(faction);
                }
            }
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static String key(String actor, String faction) {
        return "$coopNexLandingSeen." + CareerBoard.hash(json(List.of(actor, faction)));
    }
}
