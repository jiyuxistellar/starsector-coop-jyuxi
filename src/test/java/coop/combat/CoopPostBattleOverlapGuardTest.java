package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopPostBattleOverlapGuardTest {
    @Test
    void exactReturnedPartnerCannotOpenAnotherEncounterWhileStillOverlapping() {
        var fixture = new Fixture();
        fixture.returned("battle", Set.of("A", "B"));
        assertTrue(fixture.blocks(fixture.b));
        assertFalse(fixture.blocks(fixture.c));
        assertFalse(fixture.blocks(fixture.ordinaryNpc));

        // A participant coming back from its after-battle screen in a later pump frame
        // reuses the same pair. It need not be the engine object observed at the start.
        fixture.remote.put("B", new Fleet(fixture.location));
        assertFalse(fixture.blocks(fixture.b));
        assertTrue(fixture.blocks(fixture.remote.get("B")));
    }

    @Test
    void separatingClearsOnlyThatPairAndCannotRestartAnOldRoundWindow() {
        var fixture = new Fixture();
        fixture.returned("battle", Set.of("A", "B", "C"));
        fixture.b.position.x = 500f;
        fixture.guard.advance("session", "A", fixture.a.api, fixture::mirror, 1_100);
        fixture.b.position.x = 0f;
        assertFalse(fixture.blocks(fixture.b));
        assertTrue(fixture.blocks(fixture.c));

        fixture.returned("battle", Set.of("A", "B", "C"));
        assertFalse(fixture.blocks(fixture.b));
        fixture.returned("pursuit", Set.of("A", "B"));
        assertTrue(fixture.blocks(fixture.b));
    }

    @Test
    void ghostRosterAndNewSessionCannotGrantAWindowAndValidWindowExpires() {
        var fixture = new Fixture();
        fixture.returned("spectator", Set.of("B", "C"));
        assertFalse(fixture.blocks(fixture.b));
        fixture.returned("solo", Set.of("A"));
        assertFalse(fixture.blocks(fixture.b));

        fixture.returned("battle", Set.of("A", "B"));
        fixture.now += CoopPostBattleOverlapGuard.MAX_WINDOW_MILLIS;
        assertFalse(fixture.blocks(fixture.b));

        fixture.returned("second-battle", Set.of("A", "B"));
        fixture.guard.advance("new-session", "A", fixture.a.api, fixture::mirror, fixture.now);
        assertFalse(fixture.blocks(fixture.b));
    }

    @Test
    void aLateMirrorCanArriveAfterLocalCampaignReturnsAndThenLeaveItsLocation() {
        var fixture = new Fixture();
        var partner = fixture.remote.remove("B");
        fixture.returned("battle", Set.of("A", "B"));
        fixture.guard.advance("session", "A", fixture.a.api, fixture::mirror, 5_000);
        fixture.now = 10_000;
        assertFalse(fixture.blocks(partner));
        fixture.remote.put("B", partner);
        assertTrue(fixture.blocks(partner));

        partner.location = fixture.otherLocation;
        fixture.guard.advance("session", "A", fixture.a.api, fixture::mirror, fixture.now);
        partner.location = fixture.location;
        assertFalse(fixture.blocks(partner));
    }

    private static final class Fixture {
        final LocationAPI location = location();
        final LocationAPI otherLocation = location();
        final Fleet a = new Fleet(location);
        final Fleet b = new Fleet(location);
        final Fleet c = new Fleet(location);
        final Fleet ordinaryNpc = new Fleet(location);
        final Map<String, Fleet> remote = new HashMap<>(Map.of("B", b, "C", c));
        final CoopPostBattleOverlapGuard guard = new CoopPostBattleOverlapGuard();
        long now = 1_000;

        void returned(String round, Set<String> roster) {
            guard.returned("session", round, "A", roster, now);
        }

        CampaignFleetAPI mirror(String player) {
            var fleet = remote.get(player);
            return fleet == null ? null : fleet.api;
        }

        boolean blocks(Fleet target) {
            return guard.blocks("session", "A", a.api, target.api, this::mirror, now);
        }
    }

    private static final class Fleet {
        final Vector2f position = new Vector2f();
        LocationAPI location;
        final CampaignFleetAPI api = (CampaignFleetAPI) Proxy.newProxyInstance(
                CampaignFleetAPI.class.getClassLoader(), new Class<?>[]{CampaignFleetAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getContainingLocation" -> location;
                    case "getLocation" -> position;
                    case "getRadius" -> 50f;
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });

        Fleet(LocationAPI location) { this.location = location; }
    }

    private static LocationAPI location() {
        return (LocationAPI) Proxy.newProxyInstance(LocationAPI.class.getClassLoader(),
                new Class<?>[]{LocationAPI.class}, (proxy, method, args) ->
                        ProxyDefaults.defaultValue(method.getReturnType()));
    }
}
