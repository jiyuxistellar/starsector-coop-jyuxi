package coop.fleet;

import com.fs.starfarer.api.campaign.*;
import java.util.*;
import java.util.function.Consumer;

/** Engine adapter for NPC enumeration. Each pass owns its identity set; no cross-frame cache. */
final class CoopNpcFleetSource {
    interface Discovery {
        List<LocationAPI> allLocations(SectorAPI sector);
        void forEachSpecial(SectorAPI sector, Consumer<CampaignFleetAPI> output);
        boolean isMirror(CampaignFleetAPI fleet);
    }
    private final Discovery discovery;

    CoopNpcFleetSource(Discovery discovery) {
        this.discovery = Objects.requireNonNull(discovery, "discovery");
    }

    void forEachAll(SectorAPI sector, Consumer<CampaignFleetAPI> output) {
        var pass = new Pass(sector.getPlayerFleet(), output);
        for (LocationAPI location : discovery.allLocations(sector)) pass.location(location);
        discovery.forEachSpecial(sector, pass::accept);
    }

    void forEachActive(SectorAPI sector, List<LocationAPI> locations, Consumer<CampaignFleetAPI> output) {
        var pass = new Pass(sector.getPlayerFleet(), output);
        for (LocationAPI location : locations) pass.location(location);
        discovery.forEachSpecial(sector, pass::accept);
    }

    private final class Pass {
        private final CampaignFleetAPI player;
        private final Consumer<CampaignFleetAPI> output;
        private final Set<CampaignFleetAPI> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        Pass(CampaignFleetAPI player, Consumer<CampaignFleetAPI> output) {
            this.player = player; this.output = output;
        }
        void location(LocationAPI location) {
            if (location != null) for (CampaignFleetAPI fleet : location.getFleets()) accept(fleet);
        }
        void accept(CampaignFleetAPI fleet) {
            if (fleet != null && fleet != player && !discovery.isMirror(fleet)
                    && !fleet.isStationMode() && seen.add(fleet)) output.accept(fleet);
        }
    }
}
