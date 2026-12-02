package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeDiktatPatrolMotionTest {
    @Test void followsTheSamePatrolAcrossLocationsAndIgnoresAnUnknownDestination() {
        var game = new World();
        var motion = new NativeDiktatPatrolMotion("second", 17f, -25f);
        assertEquals(motion, NativeDiktatPatrolMotion.read(motion.wire()));
        assertFalse(new NativeDiktatPatrolMotion("missing", 10f, 20f).apply(game.sector, game.patrol));
        assertSame(game.first.api, game.patrol.getContainingLocation());
        assertTrue(motion.apply(game.sector, game.patrol));
        assertSame(game.second.api, game.patrol.getContainingLocation());
        assertEquals(List.of(game.patrol), game.second.fleets);
        assertTrue(game.first.fleets.isEmpty());
        assertEquals(new Vector2f(17f, -25f), game.patrol.getLocation());
    }

    @Test void restoresTheSourceWhenNativePlacementDoesNotComplete() {
        var game = new World();
        game.second.accept = false;
        assertFalse(new NativeDiktatPatrolMotion("second", 17f, -25f).apply(game.sector, game.patrol));
        assertSame(game.first.api, game.patrol.getContainingLocation());
        assertEquals(List.of(game.patrol), game.first.fleets);
        assertTrue(game.second.fleets.isEmpty());
        assertEquals(new Vector2f(1f, 2f), game.patrol.getLocation());
    }

    private static final class World {
        private LocationAPI containing;
        private final Vector2f position = new Vector2f(1f, 2f);
        private final Area first = new Area("first");
        private final Area second = new Area("second");
        private final CampaignFleetAPI patrol = ApiProxies.proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId" -> "native-patrol";
            case "getContainingLocation" -> containing;
            case "getLocation" -> position;
            case "setLocation" -> { position.set((Float) args[0], (Float) args[1]); yield null; }
            default -> null;
        });
        private final SectorAPI sector = ApiProxies.proxy(SectorAPI.class, (name, args) ->
                name.equals("getAllLocations") ? List.of(first.api, second.api) : null);

        World() {
            first.api.addEntity(patrol);
        }

        private final class Area {
            private final List<CampaignFleetAPI> fleets = new ArrayList<>();
            private final LocationAPI api;
            private boolean accept = true;

            Area(String id) {
                api = ApiProxies.proxy(LocationAPI.class, (name, args) -> switch (name) {
                    case "getId" -> id;
                    case "getFleets" -> List.copyOf(fleets);
                    case "removeEntity" -> { fleets.remove(args[0]); containing = null; yield null; }
                    case "addEntity" -> {
                        if (accept) {
                            fleets.add((CampaignFleetAPI) args[0]);
                            containing = apiLocation(id);
                        }
                        yield null;
                    }
                    default -> null;
                });
            }
        }

        private LocationAPI apiLocation(String id) {
            return "first".equals(id) ? first.api : second.api;
        }
    }
}
