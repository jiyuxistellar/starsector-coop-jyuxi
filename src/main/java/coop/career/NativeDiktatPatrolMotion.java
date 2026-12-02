package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.List;

/** Positions from the exact owner-local native patrol, in the room's location namespace. */
record NativeDiktatPatrolMotion(String location, float x, float y) {
    NativeDiktatPatrolMotion {
        CareerBoard.word(location, 200);
        if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("invalid patrol position");
    }

    static NativeDiktatPatrolMotion capture(CampaignFleetAPI fleet) {
        var location = fleet.getContainingLocation();
        var position = fleet.getLocation();
        return location == null || position == null || !location.getFleets().contains(fleet) ? null
                : new NativeDiktatPatrolMotion(CoopWorldIdentityRegistry.locationKey(location), position.x, position.y);
    }

    List<String> wire() {
        return List.of(location, Float.toHexString(x), Float.toHexString(y));
    }

    static NativeDiktatPatrolMotion read(Object raw) {
        if (!(raw instanceof List<?> row) || row.size() != 3) throw new IllegalArgumentException("invalid patrol position");
        var position = new NativeDiktatPatrolMotion((String) row.get(0),
                Float.parseFloat((String) row.get(1)), Float.parseFloat((String) row.get(2)));
        if (!position.wire().equals(row)) throw new IllegalArgumentException("noncanonical patrol position");
        return position;
    }

    boolean apply(SectorAPI sector, CampaignFleetAPI fleet) {
        var destination = CoopWorldIdentityRegistry.resolveLocation(sector, location);
        var current = fleet.getContainingLocation();
        var position = fleet.getLocation();
        if (current == null || destination == null || position == null || !current.getFleets().contains(fleet)) return false;
        if (current != destination) {
            if (destination.getFleets().stream().anyMatch(other -> fleet.getId().equals(other.getId()))) return false;
            if (!relocate(fleet, current, destination)) return false;
        }
        fleet.setLocation(x, y);
        return true;
    }

    private static boolean relocate(CampaignFleetAPI fleet, LocationAPI current, LocationAPI destination) {
        boolean placed = false;
        try {
            current.removeEntity(fleet);
            destination.addEntity(fleet);
            placed = fleet.getContainingLocation() == destination && destination.getFleets().contains(fleet)
                    && !current.getFleets().contains(fleet);
            return placed;
        } finally {
            if (!placed) {
                if (destination.getFleets().contains(fleet)) destination.removeEntity(fleet);
                if (!current.getFleets().contains(fleet)) current.addEntity(fleet);
            }
        }
    }
}
