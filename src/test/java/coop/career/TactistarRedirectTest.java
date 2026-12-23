package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class TactistarRedirectTest {
    @Test void theCommandFleetRecognizesOnlyTheCurrentVisitorAmongAllSeats() {
        var location = proxy(LocationAPI.class, (name, args) -> null);
        var positions = new LinkedHashMap<String, Vector2f>();
        var seats = new LinkedHashMap<String, CampaignFleetAPI>();
        for (String id : List.of("H", "A", "B", "C")) {
            var point = new Vector2f(3000, 0);
            positions.put(id, point);
            seats.put(id, fleet(location, id, point, VisibilityLevel.COMPOSITION_DETAILS));
        }
        var command = fleet(location, "command", new Vector2f(), VisibilityLevel.COMPOSITION_DETAILS);
        var hidden = fleet(location, "hidden", new Vector2f(), VisibilityLevel.NONE);
        for (String actor : seats.keySet()) {
            positions.get(actor).set(25, 0);
            for (var seat : seats.entrySet()) {
                assertEquals(actor.equals(seat.getKey()), CareerMercenaryContract.inContact(seat.getValue(), command));
                assertFalse(CareerMercenaryContract.inContact(seat.getValue(), hidden));
            }
            positions.get(actor).set(3000, 0);
        }
    }

    private static CampaignFleetAPI fleet(LocationAPI location, String id, Vector2f position, VisibilityLevel visibility) {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getLocation" -> position;
            case "getContainingLocation" -> location;
            case "getVisibilityLevelTo" -> visibility;
            case "isAlive" -> true;
            default -> null;
        });
    }
}
