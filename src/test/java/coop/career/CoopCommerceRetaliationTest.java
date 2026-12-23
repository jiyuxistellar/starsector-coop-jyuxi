package coop.career;

import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static coop.career.CoopCommerceRetaliation.Kind.RAIDER;
import static coop.career.CoopCommerceRetaliation.Kind.TRADE;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopCommerceRetaliationTest {
    @Test void delegatedDefeatUsesOrdinaryFleetPointLossesWithoutProducingAWinningReceipt() {
        for (String actor : List.of("A", "B", "C")) {
            var save = new LinkedHashMap<String, Object>();
            var round = CoopEncounterRounds.seal(save, "round", "", actor, actor, Set.of("H", "A", "B", "C"),
                    List.of("trader", "raider", "wing"));
            CoopCommerceRetaliation.freeze(save, round, "trader", TRADE, List.of(ship("freighter", 6)));
            CoopCommerceRetaliation.freeze(save, round, "raider", RAIDER, List.of(ship("skirmisher", 6), ship("survivor", 12)));
            CoopCommerceRetaliation.freeze(save, round, "wing", RAIDER, List.of(ship("escort", 6)));
            CoopCommerceRetaliation.freeze(save, round, "trader", TRADE, List.of(ship("freighter", 90)));

            assertNull(CoopCommerceRetaliation.verifiedLosses(save, round, "raider", Set.of("freighter", "skirmisher")));
            assertEquals(new CoopCommerceRetaliation.Increment(RAIDER, 1),
                    CoopCommerceRetaliation.verifiedLosses(save, round, "wing", Set.of("escort")));
            assertEquals(new CoopCommerceRetaliation.Increment(RAIDER, 0),
                    CoopCommerceRetaliation.verifiedLosses(save, round, "raider", Set.of("skirmisher")));
            assertEquals(new CoopCommerceRetaliation.Increment(TRADE, 2),
                    CoopCommerceRetaliation.verifiedLosses(save, round, "trader", Set.of("freighter")));

            var restored = new LinkedHashMap<>(save);
            assertNull(CoopCommerceRetaliation.verifiedLosses(restored, round, "trader", Set.of("freighter")));
            assertNull(CoopEncounterRounds.defeat(restored, round.id(), "trader"));
            assertNull(CoopEncounterRounds.casualties(restored, round.id(), "trader"));
            assertTrue(new CareerTransfers(restored, "staff").pending(actor).isEmpty());

            var pursuit = CoopEncounterRounds.seal(restored, "pursuit", round.id(), actor, actor, Set.of(actor), List.of("raider"));
            CoopCommerceRetaliation.freeze(restored, pursuit, "raider", RAIDER, List.of(ship("skirmisher", 6), ship("survivor", 12)));
            assertNull(CoopCommerceRetaliation.verifiedLosses(restored, pursuit, "raider", Set.of("skirmisher")));
            assertEquals(new CoopCommerceRetaliation.Increment(RAIDER, 1),
                    CoopCommerceRetaliation.verifiedLosses(restored, pursuit, "raider", Set.of("survivor")));
        }
    }

    private static FleetMemberAPI ship(String id, int points) {
        return proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getFleetPointCost" -> points;
            default -> null;
        });
    }
}
